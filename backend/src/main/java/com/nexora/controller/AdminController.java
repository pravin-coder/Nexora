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
import com.nexora.service.DiskSafetyService;
import com.nexora.service.SsoService;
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

import java.lang.management.ManagementFactory;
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
    private final DiskSafetyService diskSafetyService;
    private final SsoService ssoService;
    private final ConcurrencyControlService concurrencyControlService;
    private final ThumbnailService thumbnailService;
    private final NexoraProperties properties;

    public record UpdateUserRequest(Long quotaBytes, Boolean enabled) {}
    public record ResetPasswordRequest(@NotBlank @Size(min = 8, max = 128) String newPassword) {}
    public record DiskPolicyRequest(Boolean hardReserveEnabled) {}
    public record SsoPolicyRequest(Boolean enabled, Boolean allowAutoProvision, Boolean allowAccountLinkingByEmail) {}

    public AdminController(
            UserRepository userRepository,
            FileItemRepository fileItemRepository,
            RefreshTokenRepository refreshTokenRepository,
            UploadSessionRepository uploadSessionRepository,
            AuditLogRepository auditLogRepository,
            AuthService authService,
            PasswordEncoder passwordEncoder,
            DiskSafetyService diskSafetyService,
            SsoService ssoService,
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
        this.diskSafetyService = diskSafetyService;
        this.ssoService = ssoService;
        this.concurrencyControlService = concurrencyControlService;
        this.thumbnailService = thumbnailService;
        this.properties = properties;
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        Runtime rt = Runtime.getRuntime();
        DiskSafetyService.DiskStatus disk = diskSafetyService.getDiskStatus();
        FileItemRepository.StorageCategoryBreakdown categories = fileItemRepository.getGlobalStorageBreakdown();
        SsoService.SsoStatusDto sso = ssoService.getStatus();

        return Map.of(
                "users", Map.of(
                        "total", userRepository.countUsers(),
                        "totalUsedBytes", userRepository.totalUsedBytes(),
                        "totalFiles", fileItemRepository.countFiles()
                ),
                "categories", Map.of(
                        "imagesBytes", categories.imagesBytes(),
                        "videosBytes", categories.videosBytes(),
                        "audioBytes", categories.audioBytes(),
                        "otherBytes", categories.otherBytes()
                ),
                "sso", Map.of(
                        "enabled", sso.enabled(),
                        "configured", sso.configured(),
                        "providerName", sso.providerName(),
                        "allowAutoProvision", sso.allowAutoProvision(),
                        "allowAccountLinkingByEmail", sso.allowAccountLinkingByEmail()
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
                        "totalBytes", disk.totalBytes(),
                        "freeBytes", disk.freeBytes(),
                        "usedBytes", disk.usedBytes(),
                        "reserveBytes", disk.reserveBytes(),
                        "hardReserveEnabled", disk.hardReserveEnabled(),
                        "lowSpaceWarning", disk.lowSpaceWarning()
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

    @PatchMapping("/settings/disk-policy")
    public DiskSafetyService.DiskStatus updateDiskPolicy(
            @AuthenticationPrincipal NexoraPrincipal admin,
            @RequestBody DiskPolicyRequest req,
            HttpServletRequest request
    ) {
        if (req == null || req.hardReserveEnabled() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "hardReserveEnabled is required");
        }
        diskSafetyService.setHardReserveEnabled(req.hardReserveEnabled());
        auditLogRepository.log(
                admin.userId(), admin.email(), "ADMIN_UPDATE_DISK_POLICY", "SYSTEM", "disk-policy",
                "hardReserveEnabled=" + req.hardReserveEnabled(),
                ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );
        return diskSafetyService.getDiskStatus();
    }

    @PatchMapping("/settings/sso-policy")
    public SsoService.SsoStatusDto updateSsoPolicy(
            @AuthenticationPrincipal NexoraPrincipal admin,
            @RequestBody SsoPolicyRequest req,
            HttpServletRequest request
    ) {
        SsoService.SsoStatusDto updated = ssoService.updatePolicy(
                req == null ? null : req.enabled(),
                req == null ? null : req.allowAutoProvision(),
                req == null ? null : req.allowAccountLinkingByEmail()
        );
        auditLogRepository.log(
                admin.userId(), admin.email(), "ADMIN_UPDATE_SSO_POLICY", "SYSTEM", "sso-policy",
                "enabled=" + updated.enabled() + ", autoProvision=" + updated.allowAutoProvision()
                        + ", emailLinking=" + updated.allowAccountLinkingByEmail(),
                ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );
        return updated;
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
