package com.nexora.controller;

import com.nexora.config.NexoraProperties;
import com.nexora.exception.ApiException;
import com.nexora.model.AuditLogRecord;
import com.nexora.model.UserRecord;
import com.nexora.repository.AuditLogRepository;
import com.nexora.repository.FileItemRepository;
import com.nexora.repository.RefreshTokenRepository;
import com.nexora.repository.UploadSessionRepository;
import com.nexora.repository.UserRepository;
import com.nexora.security.NexoraPrincipal;
import com.nexora.service.AuthService;
import com.nexora.service.ConcurrencyControlService;
import com.nexora.service.StoragePathService;
import com.nexora.service.ThumbnailService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminController {
    private final UserRepository userRepository;
    private final FileItemRepository fileItemRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final UploadSessionRepository uploadSessionRepository;
    private final AuditLogRepository auditLogRepository;
    private final AuthService authService;
    private final PasswordEncoder passwordEncoder;
    private final StoragePathService storagePathService;
    private final ConcurrencyControlService concurrencyControlService;
    private final ThumbnailService thumbnailService;
    private final NexoraProperties properties;

    public record UpdateUserRequest(Long quotaBytes, Boolean enabled) {}
    public record ResetPasswordRequest(@NotBlank @Size(min = 8, max = 128) String newPassword) {}

    public AdminController(
            UserRepository userRepository,
            FileItemRepository fileItemRepository,
            RefreshTokenRepository refreshTokenRepository,
            UploadSessionRepository uploadSessionRepository,
            AuditLogRepository auditLogRepository,
            AuthService authService,
            PasswordEncoder passwordEncoder,
            StoragePathService storagePathService,
            ConcurrencyControlService concurrencyControlService,
            ThumbnailService thumbnailService,
            NexoraProperties properties
    ) {
        this.userRepository = userRepository;
        this.fileItemRepository = fileItemRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.uploadSessionRepository = uploadSessionRepository;
        this.auditLogRepository = auditLogRepository;
        this.authService = authService;
        this.passwordEncoder = passwordEncoder;
        this.storagePathService = storagePathService;
        this.concurrencyControlService = concurrencyControlService;
        this.thumbnailService = thumbnailService;
        this.properties = properties;
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        Runtime rt = Runtime.getRuntime();
        long diskTotal = 0L;
        long diskFree = 0L;
        try {
            Path root = storagePathService.getStorageRoot();
            if (Files.exists(root)) {
                FileStore store = Files.getFileStore(root);
                diskTotal = store.getTotalSpace();
                diskFree = store.getUsableSpace();
            }
        } catch (IOException ignored) {}

        return Map.of(
                "users", Map.of(
                        "total", userRepository.countUsers(),
                        "totalUsedBytes", userRepository.totalUsedBytes(),
                        "totalFiles", fileItemRepository.countFiles()
                ),
                "uploads", Map.of(
                        "active", concurrencyControlService.getActiveUploads(),
                        "maxConcurrent", concurrencyControlService.getMaxConcurrentUploads(),
                        "waiting", concurrencyControlService.getWaitingUploads(),
                        "rejected", concurrencyControlService.getRejectedUploads(),
                        "activeChunkSessions", uploadSessionRepository.countActive()
                ),
                "thumbnails", Map.of(
                        "activeWorkers", thumbnailService.getActiveWorkers(),
                        "maxWorkers", thumbnailService.getMaxWorkers(),
                        "queueSize", thumbnailService.getQueueSize(),
                        "queueCapacity", thumbnailService.getQueueCapacity(),
                        "completed", thumbnailService.getCompletedCount(),
                        "failed", thumbnailService.getFailedCount(),
                        "rejected", thumbnailService.getRejectedCount()
                ),
                "disk", Map.of(
                        "totalBytes", diskTotal,
                        "freeBytes", diskFree,
                        "usedBytes", Math.max(0L, diskTotal - diskFree)
                ),
                "jvm", Map.of(
                        "usedMemoryBytes", rt.totalMemory() - rt.freeMemory(),
                        "maxMemoryBytes", rt.maxMemory(),
                        "availableProcessors", rt.availableProcessors(),
                        "uptimeSeconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000L
                ),
                "db", Map.of(
                        "status", "UP",
                        "engine", "SQLite (WAL)"
                )
        );
    }

    @GetMapping("/users")
    public List<AuthService.UserProfileDto> listUsers() {
        return userRepository.findAll().stream()
                .map(authService::toProfile)
                .toList();
    }

    @Transactional
    @PatchMapping("/users/{id}")
    public AuthService.UserProfileDto updateUser(
            @AuthenticationPrincipal NexoraPrincipal admin,
            @PathVariable String id,
            @RequestBody UpdateUserRequest req,
            HttpServletRequest request
    ) {
        UserRecord target = userRepository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "User not found"));
        if (req.quotaBytes() != null && req.quotaBytes() < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Quota must be non-negative");
        }
        if (Boolean.FALSE.equals(req.enabled()) && target.id().equals(admin.userId())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Admins cannot disable their own account");
        }
        userRepository.updateQuotaAndEnabled(id, req.quotaBytes(), req.enabled());
        boolean disabled = Boolean.FALSE.equals(req.enabled());
        if (disabled) {
            userRepository.incrementTokenVersion(id);
            refreshTokenRepository.revokeAllForUser(id);
        }
        auditLogRepository.log(
                admin.userId(), admin.email(), "ADMIN_UPDATE_USER", "USER", id,
                "quotaBytes=" + req.quotaBytes() + ", enabled=" + req.enabled()
                        + (disabled ? "; token_version incremented and all sessions revoked" : ""),
                ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );
        return authService.toProfile(userRepository.findById(id).orElseThrow());
    }

    @Transactional
    @PostMapping("/users/{id}/reset-password")
    public ResponseEntity<Void> resetPassword(
            @AuthenticationPrincipal NexoraPrincipal admin,
            @PathVariable String id,
            @Valid @RequestBody ResetPasswordRequest req,
            HttpServletRequest request
    ) {
        userRepository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "User not found"));
        userRepository.updatePasswordHash(id, passwordEncoder.encode(req.newPassword()));
        userRepository.incrementTokenVersion(id);
        refreshTokenRepository.revokeAllForUser(id);
        auditLogRepository.log(
                admin.userId(), admin.email(), "ADMIN_RESET_PASSWORD", "USER", id,
                "Password reset by admin; token_version incremented and all sessions revoked",
                ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/audit-logs")
    public List<AuditLogRecord> auditLogs(@RequestParam(defaultValue = "100") int limit) {
        return auditLogRepository.findRecent(limit);
    }
}
