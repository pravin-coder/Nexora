package com.nexora.model;

import java.time.Instant;

public record FileItemRecord(
        String id,
        String ownerId,
        String parentId,
        String name,
        boolean folder,
        String mimeType,
        long sizeBytes,
        String storageRelPath,
        String thumbnailRelPath,
        String thumbnailStatus,
        String sha256,
        Instant takenAt,
        boolean trashed,
        Instant trashedAt,
        String trashedByParentId,
        Instant createdAt,
        Instant updatedAt
) {}
