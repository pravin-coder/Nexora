package com.nexora.service;

import com.nexora.config.NexoraProperties;
import com.nexora.exception.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class DiskSafetyService {
    private static final Logger log = LoggerFactory.getLogger(DiskSafetyService.class);

    public record DiskStatus(
            long totalBytes,
            long freeBytes,
            long usedBytes,
            long reserveBytes,
            boolean hardReserveEnabled,
            boolean lowSpaceWarning
    ) {}

    private final NexoraProperties properties;
    private final StoragePathService storagePathService;
    private final AtomicBoolean hardReserveEnabled;

    public DiskSafetyService(NexoraProperties properties, StoragePathService storagePathService) {
        this.properties = properties;
        this.storagePathService = storagePathService;
        this.hardReserveEnabled = new AtomicBoolean(properties.isHardDiskReserve());
    }

    public boolean isHardReserveEnabled() {
        return hardReserveEnabled.get();
    }

    public void setHardReserveEnabled(boolean enabled) {
        hardReserveEnabled.set(enabled);
    }

    public long getReserveBytes() {
        return Math.max(0L, properties.getDiskReserveBytes());
    }

    /**
     * Checks server-wide free disk space before accepting an upload.
     * In hard-reserve mode, fails cleanly with HTTP 507 Insufficient Storage
     * before filling the disk. In over-allocation mode, logs a warning and allows.
     */
    public void checkUploadHeadroom(long incomingBytes) {
        checkPathHeadroom(storagePathService.getStorageRoot(), incomingBytes);
        checkPathHeadroom(storagePathService.getTempDir(), incomingBytes);
    }

    public void checkStorageHeadroom(long incomingBytes) {
        checkPathHeadroom(storagePathService.getStorageRoot(), incomingBytes);
    }

    private void checkPathHeadroom(Path path, long incomingBytes) {
        long reserve = getReserveBytes();
        if (reserve <= 0L) {
            return;
        }
        long required = Math.max(0L, incomingBytes) + reserve;
        long usable = readUsableSpace(path);
        if (usable < 0L) {
            return;
        }
        if (usable < required) {
            if (hardReserveEnabled.get()) {
                throw new ApiException(
                        HttpStatus.INSUFFICIENT_STORAGE,
                        "Server storage is nearly full. Please free space or ask an admin to adjust disk reserve."
                );
            }
            log.warn(
                    "Disk headroom below configured reserve for {} (usable={} bytes, required={} bytes), allowing upload because hard reserve is disabled",
                    path, usable, required
            );
        }
    }

    public DiskStatus getDiskStatus() {
        long total = 0L;
        long free = 0L;
        try {
            Path root = storagePathService.getStorageRoot();
            if (!Files.exists(root)) {
                Files.createDirectories(root);
            }
            FileStore store = Files.getFileStore(root);
            total = store.getTotalSpace();
            free = store.getUsableSpace();
        } catch (IOException e) {
            log.debug("Unable to read disk space for {}: {}", storagePathService.getStorageRoot(), e.getMessage());
        }
        long reserve = getReserveBytes();
        boolean low = reserve > 0L && free > 0L && free < reserve;
        return new DiskStatus(
                total,
                free,
                Math.max(0L, total - free),
                reserve,
                hardReserveEnabled.get(),
                low
        );
    }

    private long readUsableSpace(Path path) {
        try {
            Path probe = path;
            while (probe != null && !Files.exists(probe)) {
                probe = probe.getParent();
            }
            if (probe == null) {
                return -1L;
            }
            return Files.getFileStore(probe).getUsableSpace();
        } catch (IOException e) {
            log.debug("Could not query usable disk space for {}: {}", path, e.getMessage());
            return -1L;
        }
    }
}
