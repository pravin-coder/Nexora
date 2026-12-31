package com.nexora.model;

import java.time.Instant;

public record UserRecord(
        String id,
        String email,
        String passwordHash,
        String displayName,
        String role,
        String storageUuid,
        long quotaBytes,
        long usedBytes,
        boolean enabled,
        int tokenVersion,
        Instant createdAt,
        Instant updatedAt
) {}
