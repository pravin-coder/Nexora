package com.nexora.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.config.NexoraProperties;
import com.nexora.exception.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Coordinates external HDD/pendrive backup sync via a shared JSON bridge directory.
 * The backend container never requires privileged host access or direct block-device mounts.
 */
@Service
public class ExternalBackupService {
    private static final Logger log = LoggerFactory.getLogger(ExternalBackupService.class);
    private static final Set<String> ALLOWED_SCHEDULES = Set.of("manual", "hourly", "daily");

    public record ExternalDiskDto(
            String name,
            String label,
            String uuid,
            String filesystem,
            String mountPath,
            String size,
            long totalBytes,
            long freeBytes,
            String transport,
            boolean removable
    ) {}

    public record SyncConfigDto(
            boolean enabled,
            String targetMount,
            String schedule,
            Instant updatedAt
    ) {}

    public record SyncStatusDto(
            String state,
            String message,
            String targetMount,
            long lastSyncBytes,
            String lastSyncAt,
            String updatedAt,
            SyncConfigDto config
    ) {}

    private final Path bridgeDir;
    private final ObjectMapper objectMapper;

    public ExternalBackupService(NexoraProperties properties, ObjectMapper objectMapper) {
        this.bridgeDir = Path.of(properties.getBackupSyncDir()).toAbsolutePath().normalize();
        this.objectMapper = objectMapper;
    }

    public List<ExternalDiskDto> listDisks() {
        Path disksFile = bridgeDir.resolve("disks.json");
        if (!Files.isRegularFile(disksFile)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(disksFile.toFile(), new TypeReference<>() {});
        } catch (IOException e) {
            log.warn("Failed to read external disks inventory {}: {}", disksFile, e.getMessage());
            return List.of();
        }
    }

    public SyncConfigDto getConfig() {
        Path configFile = bridgeDir.resolve("config.json");
        if (!Files.isRegularFile(configFile)) {
            return new SyncConfigDto(false, "", "manual", null);
        }
        try {
            return objectMapper.readValue(configFile.toFile(), SyncConfigDto.class);
        } catch (IOException e) {
            log.warn("Failed to read external backup config {}: {}", configFile, e.getMessage());
            return new SyncConfigDto(false, "", "manual", null);
        }
    }

    public SyncStatusDto getStatus() {
        SyncConfigDto config = getConfig();
        Path statusFile = bridgeDir.resolve("status.json");
        if (!Files.isRegularFile(statusFile)) {
            return new SyncStatusDto(
                    config.enabled() && !config.targetMount().isBlank() ? "Disconnected" : "Disabled",
                    "Waiting for host sync bridge",
                    config.targetMount(),
                    0L,
                    null,
                    null,
                    config
            );
        }
        try {
            var node = objectMapper.readTree(statusFile.toFile());
            return new SyncStatusDto(
                    node.path("state").asText("Disconnected"),
                    node.path("message").asText(""),
                    node.path("targetMount").asText(config.targetMount()),
                    node.path("lastSyncBytes").asLong(0L),
                    node.path("lastSyncAt").isNull() ? null : node.path("lastSyncAt").asText(null),
                    node.path("updatedAt").asText(null),
                    config
            );
        } catch (IOException e) {
            log.warn("Failed to read external backup status {}: {}", statusFile, e.getMessage());
            return new SyncStatusDto("Error", "Could not read sync status file", config.targetMount(), 0L, null, null, config);
        }
    }

    public SyncConfigDto updateConfig(Boolean enabled, String targetMount, String schedule) {
        SyncConfigDto current = getConfig();
        boolean nextEnabled = enabled != null ? enabled : current.enabled();
        String nextTarget = targetMount != null ? targetMount.trim() : current.targetMount();
        String nextSchedule = schedule != null ? schedule.trim().toLowerCase() : current.schedule();

        if (!ALLOWED_SCHEDULES.contains(nextSchedule)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Schedule must be one of: manual, hourly, daily");
        }
        if (nextTarget != null && !nextTarget.isBlank()) {
            validateSafeMountPath(nextTarget);
        }
        if (nextEnabled && (nextTarget == null || nextTarget.isBlank())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Select a target mount path before enabling backup sync");
        }

        SyncConfigDto updated = new SyncConfigDto(nextEnabled, nextTarget == null ? "" : nextTarget, nextSchedule, Instant.now());
        writeJsonAtomic(bridgeDir.resolve("config.json"), updated);
        return updated;
    }

    public SyncStatusDto triggerSync(boolean dryRun) {
        SyncConfigDto config = getConfig();
        if (config.targetMount() == null || config.targetMount().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "No external disk mount path is configured");
        }
        validateSafeMountPath(config.targetMount());

        var req = java.util.Map.of(
                "action", dryRun ? "dry_run" : "sync_now",
                "requestedAt", Instant.now().toString()
        );
        writeJsonAtomic(bridgeDir.resolve("request.json"), req);

        var status = java.util.Map.of(
                "state", "Syncing",
                "message", dryRun ? "Dry-run queued for host sync worker" : "Sync queued for host sync worker",
                "targetMount", config.targetMount(),
                "lastSyncBytes", getStatus().lastSyncBytes(),
                "lastSyncAt", getStatus().lastSyncAt() == null ? "" : getStatus().lastSyncAt(),
                "updatedAt", Instant.now().toString()
        );
        writeJsonAtomic(bridgeDir.resolve("status.json"), status);
        return getStatus();
    }

    private void validateSafeMountPath(String mountPath) {
        if (!mountPath.startsWith("/") || mountPath.contains("..") || mountPath.indexOf('\0') >= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid mount path");
        }
        if (mountPath.equals("/") || mountPath.startsWith("/etc") || mountPath.startsWith("/proc")
                || mountPath.startsWith("/sys") || mountPath.startsWith("/dev") || mountPath.equals("/boot")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Refusing system directory as external backup target");
        }
    }

    private void writeJsonAtomic(Path destination, Object payload) {
        try {
            Files.createDirectories(bridgeDir);
            Path tmp = bridgeDir.resolve(destination.getFileName().toString() + ".tmp");
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), payload);
            try {
                Files.move(tmp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.error("Failed to write external backup bridge file {}", destination, e);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to update backup sync bridge state");
        }
    }
}
