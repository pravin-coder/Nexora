package com.nexora.controller;

import com.nexora.config.NexoraProperties;
import com.nexora.repository.AuditLogRepository;
import com.nexora.security.NexoraPrincipal;
import com.nexora.service.ExternalBackupService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/backup-sync")
@PreAuthorize("hasRole('ADMIN')")
public class ExternalBackupController {
    private final ExternalBackupService externalBackupService;
    private final AuditLogRepository auditLogRepository;
    private final NexoraProperties properties;

    public record UpdateConfigRequest(Boolean enabled, String targetMount, String schedule) {}
    public record TriggerSyncRequest(Boolean dryRun) {}

    public ExternalBackupController(
            ExternalBackupService externalBackupService,
            AuditLogRepository auditLogRepository,
            NexoraProperties properties
    ) {
        this.externalBackupService = externalBackupService;
        this.auditLogRepository = auditLogRepository;
        this.properties = properties;
    }

    @GetMapping("/status")
    public ExternalBackupService.SyncStatusDto status() {
        return externalBackupService.getStatus();
    }

    @GetMapping("/disks")
    public List<ExternalBackupService.ExternalDiskDto> disks() {
        return externalBackupService.listDisks();
    }

    @PatchMapping("/config")
    public ExternalBackupService.SyncConfigDto updateConfig(
            @AuthenticationPrincipal NexoraPrincipal admin,
            @RequestBody UpdateConfigRequest req,
            HttpServletRequest request
    ) {
        ExternalBackupService.SyncConfigDto updated = externalBackupService.updateConfig(
                req == null ? null : req.enabled(),
                req == null ? null : req.targetMount(),
                req == null ? null : req.schedule()
        );
        auditLogRepository.log(
                admin.userId(),
                admin.email(),
                "ADMIN_UPDATE_BACKUP_SYNC",
                "SYSTEM",
                "external-backup",
                "enabled=" + updated.enabled() + ", target=" + updated.targetMount() + ", schedule=" + updated.schedule(),
                ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );
        return updated;
    }

    @PostMapping("/trigger")
    public ExternalBackupService.SyncStatusDto trigger(
            @AuthenticationPrincipal NexoraPrincipal admin,
            @RequestBody(required = false) TriggerSyncRequest req,
            HttpServletRequest request
    ) {
        boolean dryRun = req != null && Boolean.TRUE.equals(req.dryRun());
        ExternalBackupService.SyncStatusDto status = externalBackupService.triggerSync(dryRun);
        auditLogRepository.log(
                admin.userId(),
                admin.email(),
                dryRun ? "ADMIN_BACKUP_SYNC_DRY_RUN" : "ADMIN_BACKUP_SYNC_NOW",
                "SYSTEM",
                "external-backup",
                "target=" + status.targetMount(),
                ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );
        return status;
    }
}
