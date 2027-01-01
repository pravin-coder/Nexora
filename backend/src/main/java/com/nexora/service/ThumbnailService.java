package com.nexora.service;

import com.nexora.config.NexoraProperties;
import com.nexora.repository.FileItemRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class ThumbnailService {
    private static final Logger log = LoggerFactory.getLogger(ThumbnailService.class);
    private static final int MAX_SOURCE_DIMENSION = 16_384;
    private static final long MAX_SOURCE_PIXELS = 40_000_000L;

    private final NexoraProperties properties;
    private final StoragePathService storagePathService;
    private final FileItemRepository fileItemRepository;
    private final ThreadPoolExecutor executor;
    private final AtomicLong completedCount = new AtomicLong(0);
    private final AtomicLong failedCount = new AtomicLong(0);
    private final AtomicLong rejectedCount = new AtomicLong(0);

    public ThumbnailService(
            NexoraProperties properties,
            StoragePathService storagePathService,
            FileItemRepository fileItemRepository
    ) {
        this.properties = properties;
        this.storagePathService = storagePathService;
        this.fileItemRepository = fileItemRepository;

        int workers = Math.max(1, properties.getMaxThumbnailWorkers());
        int capacity = Math.max(8, properties.getThumbnailQueueCapacity());
        AtomicInteger threadIndex = new AtomicInteger(1);

        this.executor = new ThreadPoolExecutor(
                workers,
                workers,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(capacity),
                r -> {
                    Thread t = new Thread(r, "nexora-thumb-" + threadIndex.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                }
        );
    }

    public boolean supportsThumbnail(String mimeType) {
        if (mimeType == null) return false;
        // Standard JDK ImageIO supports JPEG, PNG, GIF, and BMP (not WebP without an external reader plugin).
        return mimeType.equals("image/jpeg")
                || mimeType.equals("image/png")
                || mimeType.equals("image/gif")
                || mimeType.equals("image/bmp");
    }

    public boolean submitThumbnailJob(String fileId, String storageUuid, String sourceRelPath) {
        try {
            fileItemRepository.updateThumbnail(fileId, null, "PENDING");
            executor.execute(() -> generateThumbnail(fileId, storageUuid, sourceRelPath));
            return true;
        } catch (RejectedExecutionException ex) {
            rejectedCount.incrementAndGet();
            fileItemRepository.updateThumbnail(fileId, null, "FAILED");
            log.warn("Thumbnail queue full; rejected job for file {}", fileId);
            return false;
        }
    }

    private void generateThumbnail(String fileId, String storageUuid, String sourceRelPath) {
        try {
            Path source = storagePathService.resolveUserFile(storageUuid, sourceRelPath);
            if (!Files.exists(source)) {
                fileItemRepository.updateThumbnail(fileId, null, "FAILED");
                failedCount.incrementAndGet();
                return;
            }

            int maxDim = Math.max(128, properties.getThumbnailMaxDimension());
            BufferedImage original = null;
            try (ImageInputStream iis = ImageIO.createImageInputStream(source.toFile())) {
                if (iis != null) {
                    Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
                    if (readers.hasNext()) {
                        ImageReader reader = readers.next();
                        try {
                            reader.setInput(iis, true, true);
                            int sourceW = reader.getWidth(0);
                            int sourceH = reader.getHeight(0);
                            if (sourceW <= 0 || sourceH <= 0
                                    || sourceW > MAX_SOURCE_DIMENSION
                                    || sourceH > MAX_SOURCE_DIMENSION
                                    || (long) sourceW * (long) sourceH > MAX_SOURCE_PIXELS) {
                                log.warn("Skipping thumbnail for file {}: image dimensions {}x{} exceed safe limits",
                                        fileId, sourceW, sourceH);
                                fileItemRepository.updateThumbnail(fileId, null, "FAILED");
                                failedCount.incrementAndGet();
                                return;
                            }
                            // Subsample large images during decode to dramatically reduce JVM heap spikes
                            // when multiple photos are uploaded concurrently.
                            ImageReadParam param = reader.getDefaultReadParam();
                            int longest = Math.max(sourceW, sourceH);
                            int targetDecodeBound = maxDim * 2;
                            if (longest > targetDecodeBound) {
                                int subsampling = Math.max(1, longest / targetDecodeBound);
                                param.setSourceSubsampling(subsampling, subsampling, 0, 0);
                            }
                            original = reader.read(0, param);
                        } finally {
                            reader.dispose();
                        }
                    }
                }
            }
            if (original == null) {
                fileItemRepository.updateThumbnail(fileId, null, "FAILED");
                failedCount.incrementAndGet();
                return;
            }

            int w = original.getWidth();
            int h = original.getHeight();
            double scale = Math.min(1.0, (double) maxDim / Math.max(w, h));
            int targetW = Math.max(1, (int) Math.round(w * scale));
            int targetH = Math.max(1, (int) Math.round(h * scale));

            BufferedImage resized = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g2d = resized.createGraphics();
            g2d.setColor(Color.WHITE);
            g2d.fillRect(0, 0, targetW, targetH);
            g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2d.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g2d.drawImage(original, 0, 0, targetW, targetH, null);
            g2d.dispose();

            String thumbRelPath = "thumbs/" + fileId + ".jpg";
            Path target = storagePathService.resolveUserFile(storageUuid, thumbRelPath);
            Files.createDirectories(target.getParent());
            ImageIO.write(resized, "jpg", target.toFile());

            fileItemRepository.updateThumbnail(fileId, thumbRelPath, "READY");
            completedCount.incrementAndGet();
        } catch (IOException | RuntimeException e) {
            failedCount.incrementAndGet();
            fileItemRepository.updateThumbnail(fileId, null, "FAILED");
            log.debug("Thumbnail generation failed for file {}: {}", fileId, e.getMessage());
        } catch (OutOfMemoryError oom) {
            failedCount.incrementAndGet();
            fileItemRepository.updateThumbnail(fileId, null, "FAILED");
            log.error("Out of memory while generating thumbnail for file {}; skipping thumbnail", fileId, oom);
        }
    }

    public int getActiveWorkers() {
        return executor.getActiveCount();
    }

    public int getQueueSize() {
        return executor.getQueue().size();
    }

    public int getQueueCapacity() {
        return properties.getThumbnailQueueCapacity();
    }

    public int getMaxWorkers() {
        return properties.getMaxThumbnailWorkers();
    }

    public long getCompletedCount() {
        return completedCount.get();
    }

    public long getFailedCount() {
        return failedCount.get();
    }

    public long getRejectedCount() {
        return rejectedCount.get();
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
