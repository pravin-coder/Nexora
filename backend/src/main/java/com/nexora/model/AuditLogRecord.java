package com.nexora.model;

import java.time.Instant;

public record AuditLogRecord(
        long id,
        String actorUserId,
        String actorEmail,
        String action,
        String targetType,
        String targetId,
        String details,
        String ipAddress,
        Instant createdAt
) {}
