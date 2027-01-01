package com.nexora.controller;

import com.nexora.config.NexoraProperties;
import com.nexora.exception.ApiException;
import com.nexora.model.FileItemRecord;
import com.nexora.model.UserRecord;
import com.nexora.repository.AuditLogRepository;
import com.nexora.repository.FileItemRepository;
import com.nexora.repository.UserRepository;
import com.nexora.repository.UserSettingsRepository;
import com.nexora.security.NexoraPrincipal;
import com.nexora.service.StoragePathService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RestController
@RequestMapping("/api/v1/settings")
public class SettingsController {
    private static final Logger log = LoggerFactory.getLogger(SettingsController.class);

    private final UserSettingsRepository settingsRepository;
    private final UserRepository userRepository;
    private final FileItemRepository fileItemRepository;
    private final StoragePathService storagePathService;
    private final AuditLogRepository auditLogRepository;
    private final NexoraProperties properties;

    public record StorageSummaryDto(
            long usedBytes,
            long quotaBytes,
            long filesCount,
            long imagesBytes,
            long videosBytes,
            long audioBytes,
            long otherBytes
    ) {}

    public record UserSettingsDto(
            String theme,
            int uploadConcurrency,
            boolean notificationsEnabled,
            StorageSummaryDto storage
    ) {}

    public record UpdateSettingsRequest(
            String theme,
            Integer uploadConcurrency,
            Boolean notificationsEnabled
    ) {}

    public SettingsController(
            UserSettingsRepository settingsRepository,
            UserRepository userRepository,
            FileItemRepository fileItemRepository,
            StoragePathService storagePathService,
            AuditLogRepository auditLogRepository,
            NexoraProperties properties
    ) {
        this.settingsRepository = settingsRepository;
        this.userRepository = userRepository;
        this.fileItemRepository = fileItemRepository;
        this.storagePathService = storagePathService;
        this.auditLogRepository = auditLogRepository;
        this.properties = properties;
    }

    @GetMapping
    public UserSettingsDto getSettings(@AuthenticationPrincipal NexoraPrincipal principal) {
        UserRecord user = userRepository.findById(principal.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        UserSettingsRepository.UserSettingsRow row = settingsRepository.getOrDefault(principal.userId());
        return toDto(row, user);
    }

    @PatchMapping
    public UserSettingsDto updateSettings(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @RequestBody UpdateSettingsRequest req
    ) {
        UserRecord user = userRepository.findById(principal.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        UserSettingsRepository.UserSettingsRow current = settingsRepository.getOrDefault(principal.userId());

        String theme = current.theme();
        if (req.theme() != null && !req.theme().isBlank()) {
            String normalized = req.theme().trim().toLowerCase(Locale.ROOT);
            if (!"dark".equals(normalized) && !"light".equals(normalized)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Theme must be 'dark' or 'light'");
            }
            theme = normalized;
        }

        int concurrency = current.uploadConcurrency();
        if (req.uploadConcurrency() != null) {
            if (req.uploadConcurrency() < 1 || req.uploadConcurrency() > 3) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "uploadConcurrency must be between 1 and 3");
            }
            concurrency = req.uploadConcurrency();
        }

        boolean notifications = req.notificationsEnabled() != null
                ? req.notificationsEnabled()
                : current.notificationsEnabled();

        settingsRepository.upsert(principal.userId(), theme, concurrency, notifications);
        return toDto(settingsRepository.getOrDefault(principal.userId()), user);
    }

    /**
     * Streams a ZIP archive of the user's files directly from disk without buffering in memory.
     */
    @GetMapping("/export")
    public ResponseEntity<StreamingResponseBody> exportAllData(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @RequestParam(defaultValue = "false") boolean includeTrashed,
            HttpServletRequest request
    ) {
        UserRecord user = userRepository.findById(principal.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        List<FileItemRecord> allItems = fileItemRepository.findAllByOwner(principal.userId(), includeTrashed);

        Map<String, FileItemRecord> byId = new HashMap<>();
        for (FileItemRecord item : allItems) {
            byId.put(item.id(), item);
        }

        // Preflight every file before returning 200 OK so missing/unreadable/unsafe items are tracked explicitly.
        String storageUuid = user.storageUuid();
        List<PreparedExportEntry> prepared = new ArrayList<>();
        List<String> omittedReasons = new ArrayList<>();
        Set<String> usedEntryNames = new HashSet<>();

        for (FileItemRecord item : allItems) {
            if (item.folder()) {
                continue;
            }
            String safePath = deduplicateEntryName(buildSafeZipPath(item, byId), usedEntryNames);
            if (item.storageRelPath() == null || item.storageRelPath().isBlank()) {
                omittedReasons.add(safePath + " — missing storage reference");
                continue;
            }
            Path filePath;
            try {
                filePath = storagePathService.resolveUserFile(storageUuid, item.storageRelPath());
            } catch (SecurityException se) {
                log.warn("Skipping unsafe path during export for file {}", item.id());
                omittedReasons.add(safePath + " — unsafe storage path");
                continue;
            }
            if (!Files.isRegularFile(filePath)) {
                omittedReasons.add(safePath + " — file missing on disk");
                continue;
            }
            if (!Files.isReadable(filePath)) {
                omittedReasons.add(safePath + " — file unreadable on disk");
                continue;
            }
            usedEntryNames.add(safePath);
            prepared.add(new PreparedExportEntry(safePath, filePath, item.updatedAt().toEpochMilli()));
        }

        boolean complete = omittedReasons.isEmpty();
        auditLogRepository.log(
                principal.userId(),
                principal.email(),
                "DATA_EXPORT",
                "USER",
                principal.userId(),
                "Exported ZIP (includeTrashed=" + includeTrashed
                        + ", included=" + prepared.size()
                        + ", omitted=" + omittedReasons.size() + ")",
                ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );

        String fileName = "nexora-export-" + LocalDate.now() + ".zip";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("application/zip"));
        headers.set(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"");
        headers.set(HttpHeaders.CACHE_CONTROL, "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Nexora-Export-Complete", String.valueOf(complete));
        headers.set("X-Nexora-Export-Omitted-Count", String.valueOf(omittedReasons.size()));

        StreamingResponseBody body = outputStream -> {
            byte[] buffer = new byte[64 * 1024];
            try (ZipOutputStream zos = new ZipOutputStream(outputStream)) {
                for (PreparedExportEntry entrySpec : prepared) {
                    ZipEntry entry = new ZipEntry(entrySpec.entryPath());
                    entry.setTime(entrySpec.lastModifiedMs());
                    zos.putNextEntry(entry);
                    try (InputStream in = Files.newInputStream(entrySpec.diskPath())) {
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            zos.write(buffer, 0, read);
                        }
                    }
                    zos.closeEntry();
                }
                if (!omittedReasons.isEmpty()) {
                    ZipEntry manifest = new ZipEntry("EXPORT_MANIFEST.txt");
                    zos.putNextEntry(manifest);
                    StringBuilder sb = new StringBuilder();
                    sb.append("Nexora Export Manifest — INCOMPLETE EXPORT\n");
                    sb.append("Included files: ").append(prepared.size()).append('\n');
                    sb.append("Omitted files: ").append(omittedReasons.size()).append("\n\n");
                    sb.append("The following files could not be included:\n");
                    for (String line : omittedReasons) {
                        sb.append("- ").append(line).append('\n');
                    }
                    zos.write(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    zos.closeEntry();
                }
                zos.finish();
            }
        };

        return ResponseEntity.ok().headers(headers).body(body);
    }

    private record PreparedExportEntry(String entryPath, Path diskPath, long lastModifiedMs) {}

    private UserSettingsDto toDto(UserSettingsRepository.UserSettingsRow row, UserRecord user) {
        FileItemRepository.StorageCategoryBreakdown breakdown =
                fileItemRepository.getStorageBreakdownByOwner(user.id());
        StorageSummaryDto summary = new StorageSummaryDto(
                user.usedBytes(),
                user.quotaBytes(),
                breakdown.filesCount(),
                breakdown.imagesBytes(),
                breakdown.videosBytes(),
                breakdown.audioBytes(),
                breakdown.otherBytes()
        );
        return new UserSettingsDto(
                row.theme(),
                row.uploadConcurrency(),
                row.notificationsEnabled(),
                summary
        );
    }

    private String buildSafeZipPath(FileItemRecord item, Map<String, FileItemRecord> byId) {
        Deque<String> segments = new ArrayDeque<>();
        segments.addFirst(sanitizeSegment(item.name()));
        String parentId = item.parentId();
        Set<String> visited = new HashSet<>();
        while (parentId != null && !parentId.isBlank() && visited.add(parentId)) {
            FileItemRecord parent = byId.get(parentId);
            if (parent == null) {
                break;
            }
            segments.addFirst(sanitizeSegment(parent.name()));
            parentId = parent.parentId();
        }
        String joined = String.join("/", segments);
        return item.trashed() ? "Trash/" + joined : joined;
    }

    private String sanitizeSegment(String raw) {
        if (raw == null || raw.isBlank()) {
            return "unnamed";
        }
        String cleaned = raw.replace("\\", "/")
                .replace("\0", "")
                .replace("..", "")
                .replaceAll("^/+", "")
                .replace("/", "_")
                .trim();
        return cleaned.isEmpty() ? "unnamed" : cleaned;
    }

    private String deduplicateEntryName(String path, Set<String> used) {
        if (!used.contains(path)) {
            return path;
        }
        int slash = path.lastIndexOf('/');
        String dir = slash >= 0 ? path.substring(0, slash + 1) : "";
        String base = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String ext = dot > 0 ? base.substring(dot) : "";
        int counter = 2;
        String candidate;
        do {
            candidate = dir + stem + " (" + counter + ")" + ext;
            counter++;
        } while (used.contains(candidate));
        return candidate;
    }
}
