package com.nexora.model;

import java.time.Instant;

public record UploadSessionRecord(
        String id,
        String ownerId,
        String parentId,
        String fileName,
        String mimeType,
        long totalSize,
        int totalChunks,
        String uploadedChunks,
        String status,
        Instant createdAt,
        Instant expiresAt
) {}
