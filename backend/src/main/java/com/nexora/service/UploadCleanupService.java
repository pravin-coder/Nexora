package com.nexora.service;

import com.nexora.repository.UploadSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Set;
import java.util.stream.Stream;

@Service
public class UploadCleanupService {
    private static final Logger log = LoggerFactory.getLogger(UploadCleanupService.class);

    public record CleanupReport(int expiredSessionsMarked, int orphanedChunkDirsRemoved) {}

    private final UploadSessionRepository uploadSessionRepository;
    private final StoragePathService storagePathService;

    public UploadCleanupService(
            UploadSessionRepository uploadSessionRepository,
            StoragePathService storagePathService
    ) {
        this.uploadSessionRepository = uploadSessionRepository;
        this.storagePathService = storagePathService;
    }

    @Scheduled(
            fixedDelayString = "${nexora.upload-cleanup-interval-ms:3600000}",
            initialDelayString = "${nexora.upload-cleanup-initial-delay-ms:60000}"
    )
    public void scheduledCleanup() {
        CleanupReport report = cleanupExpiredAndOrphanedChunks();
        if (report.expiredSessionsMarked() > 0 || report.orphanedChunkDirsRemoved() > 0) {
            log.info(
                    "Upload cleanup completed: expiredSessionsMarked={}, orphanedChunkDirsRemoved={}",
                    report.expiredSessionsMarked(),
                    report.orphanedChunkDirsRemoved()
            );
        }
    }

    public CleanupReport cleanupExpiredAndOrphanedChunks() {
        Instant now = Instant.now();
        // Keep COMPLETING assemblies alive for a 15-minute lease window before treating them as crashed.
        Instant completingLeaseCutoff = now.minus(Duration.ofMinutes(15));
        int expired = uploadSessionRepository.markExpiredSessions(now);
        int staleCompleting = uploadSessionRepository.markStaleCompletingSessionsFailed(completingLeaseCutoff);
        Set<String> inFlightIds = uploadSessionRepository.findActiveSessionIds();

        Path chunksRoot = storagePathService.getTempDir().resolve("chunks").normalize();
        int removed = 0;
        if (Files.isDirectory(chunksRoot)) {
            try (Stream<Path> entries = Files.list(chunksRoot)) {
                for (Path entry : entries.toList()) {
                    if (!Files.isDirectory(entry)) {
                        continue;
                    }
                    String dirName = entry.getFileName().toString();
                    if (!inFlightIds.contains(dirName)) {
                        deleteDirectoryRecursively(entry);
                        removed++;
                    }
                }
            } catch (IOException ex) {
                log.warn("Failed to scan chunk cleanup directory {}: {}", chunksRoot, ex.getMessage());
            }
        }
        return new CleanupReport(expired + staleCompleting, removed);
    }

    private void deleteDirectoryRecursively(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ex) {
            log.warn("Failed to remove orphaned chunk directory {}: {}", dir, ex.getMessage());
        }
    }
}
