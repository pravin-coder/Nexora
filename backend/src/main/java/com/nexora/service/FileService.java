package com.nexora.service;

import com.nexora.config.NexoraProperties;
import com.nexora.exception.ApiException;
import com.nexora.model.FileItemRecord;
import com.nexora.model.UploadSessionRecord;
import com.nexora.model.UserRecord;
import com.nexora.repository.AuditLogRepository;
import com.nexora.repository.FileItemRepository;
import com.nexora.repository.UploadSessionRepository;
import com.nexora.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class FileService {
    private static final Logger log = LoggerFactory.getLogger(FileService.class);
    private static final int MAX_FILE_PAGE_SIZE = 100;

    private final NexoraProperties properties;
    private final FileItemRepository fileItemRepository;
    private final UserRepository userRepository;
    private final UploadSessionRepository uploadSessionRepository;
    private final AuditLogRepository auditLogRepository;
    private final StoragePathService storagePathService;
    private final ConcurrencyControlService concurrencyControlService;
    private final ThumbnailService thumbnailService;
    private final DiskSafetyService diskSafetyService;
    private final Object parentHierarchyLock = new Object();

    public FileService(
            NexoraProperties properties,
            FileItemRepository fileItemRepository,
            UserRepository userRepository,
            UploadSessionRepository uploadSessionRepository,
            AuditLogRepository auditLogRepository,
            StoragePathService storagePathService,
            ConcurrencyControlService concurrencyControlService,
            ThumbnailService thumbnailService,
            DiskSafetyService diskSafetyService
    ) {
        this.properties = properties;
        this.fileItemRepository = fileItemRepository;
        this.userRepository = userRepository;
        this.uploadSessionRepository = uploadSessionRepository;
        this.auditLogRepository = auditLogRepository;
        this.storagePathService = storagePathService;
        this.concurrencyControlService = concurrencyControlService;
        this.thumbnailService = thumbnailService;
        this.diskSafetyService = diskSafetyService;
    }

    public List<FileItemRecord> list(String ownerId, String parentId, boolean trashed, String search) {
        List<FileItemRecord> items;
        if (search != null && !search.isBlank()) {
            items = fileItemRepository.searchByName(ownerId, search, trashed);
        } else if (parentId != null && !parentId.isBlank()) {
            ensureFolderOwned(ownerId, parentId);
            items = fileItemRepository.listByParent(ownerId, parentId, trashed);
        } else {
            items = fileItemRepository.listByParent(ownerId, null, trashed);
        }
        return addFolderStats(ownerId, items);
    }

    public record FilePage(List<FileItemRecord> items, long totalCount, int offset, int limit) {}

    public FilePage listPage(
            String ownerId,
            String parentId,
            boolean trashed,
            String search,
            boolean foldersOnly,
            String sortField,
            boolean descending,
            int limit,
            int offset
    ) {
        if (limit < 1 || limit > MAX_FILE_PAGE_SIZE || offset < 0) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "Page limit must be between 1 and " + MAX_FILE_PAGE_SIZE + " and offset must be non-negative"
            );
        }
        String sortCandidate = sortField == null ? "name" : sortField.trim().toLowerCase(Locale.ROOT);
        String normalizedSort = switch (sortCandidate) {
            case "name", "size", "updated" -> sortCandidate;
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid sort field");
        };
        String normalizedSearch = search == null || search.isBlank() ? null : search.trim();
        String normalizedParent = parentId == null || parentId.isBlank() ? null : parentId;
        if (!trashed && normalizedSearch == null && normalizedParent != null) {
            ensureFolderOwned(ownerId, normalizedParent);
        }

        List<FileItemRecord> items = fileItemRepository.listPage(
                ownerId,
                normalizedParent,
                trashed,
                normalizedSearch,
                foldersOnly,
                normalizedSort,
                descending,
                limit,
                offset
        );
        if (!foldersOnly) {
            items = addFolderStats(ownerId, items);
        }
        long totalCount = fileItemRepository.countPage(
                ownerId, normalizedParent, trashed, normalizedSearch, foldersOnly
        );
        return new FilePage(items, totalCount, offset, limit);
    }

    public List<FileItemRecord> findChildrenByNames(String ownerId, String parentId, List<String> names) {
        if (names == null || names.isEmpty() || names.size() > 500
                || names.stream().anyMatch(name -> name == null || name.isBlank())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Provide between 1 and 500 non-empty file names");
        }
        String normalizedParent = parentId == null || parentId.isBlank() ? null : parentId;
        if (normalizedParent != null) {
            ensureFolderOwned(ownerId, normalizedParent);
        }
        return fileItemRepository.findChildrenByNames(ownerId, normalizedParent, names);
    }

    private List<FileItemRecord> addFolderStats(String ownerId, List<FileItemRecord> items) {
        List<String> folderIds = items.stream()
                .filter(FileItemRecord::folder)
                .map(FileItemRecord::id)
                .toList();
        Map<String, FileItemRepository.FolderStats> stats =
                fileItemRepository.getFolderStats(ownerId, folderIds);
        return items.stream().map(item -> {
            if (!item.folder()) {
                return item;
            }
            FileItemRepository.FolderStats folderStats = stats.get(item.id());
            if (folderStats == null) {
                return item;
            }
            Instant updatedAt = folderStats.updatedAt() != null
                    && folderStats.updatedAt().isAfter(item.updatedAt())
                    ? folderStats.updatedAt()
                    : item.updatedAt();
            return new FileItemRecord(
                    item.id(), item.ownerId(), item.parentId(), item.name(), true, item.mimeType(),
                    folderStats.sizeBytes(), item.storageRelPath(), item.thumbnailRelPath(),
                    item.thumbnailStatus(), item.sha256(), item.takenAt(), item.trashed(),
                    item.trashedAt(), item.trashedByParentId(), item.createdAt(), updatedAt
            );
        }).toList();
    }

    private void touchFolderAncestors(String ownerId, String parentId, Instant timestamp) {
        Set<String> visited = new HashSet<>();
        String currentId = parentId;
        while (currentId != null && !currentId.isBlank() && visited.add(currentId)) {
            Optional<FileItemRecord> parentOpt = fileItemRepository.findByIdAndOwner(currentId, ownerId);
            if (parentOpt.isEmpty() || !parentOpt.get().folder()) {
                return;
            }
            FileItemRecord parent = parentOpt.get();
            fileItemRepository.updateFolderModifiedAt(parent.id(), ownerId, timestamp);
            currentId = parent.parentId();
        }
    }

    public FileItemRecord createFolder(String ownerId, String rawName, String parentId, String ip, String email) {
        String name = storagePathService.sanitizeFileName(rawName);
        if (parentId != null && !parentId.isBlank()) {
            ensureFolderOwned(ownerId, parentId);
        } else {
            parentId = null;
        }
        Instant now = Instant.now();
        FileItemRecord folder = new FileItemRecord(
                UUID.randomUUID().toString(),
                ownerId,
                parentId,
                name,
                true,
                null,
                0L,
                null,
                null,
                "NONE",
                null,
                null,
                false,
                null,
                null,
                now,
                now
        );
        fileItemRepository.insert(folder);
        touchFolderAncestors(ownerId, parentId, now);
        auditLogRepository.log(ownerId, email, "FOLDER_CREATE", "FOLDER", folder.id(), name, ip);
        return folder;
    }

    public FileItemRecord uploadMultipart(
            String ownerId,
            String storageUuid,
            String email,
            MultipartFile file,
            String parentId,
            String ip
    ) {
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Uploaded file is empty");
        }
        if (file.getSize() > properties.getMaxFileSizeBytes()) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "File exceeds maximum allowed size");
        }
        if (parentId != null && !parentId.isBlank()) {
            ensureFolderOwned(ownerId, parentId);
        } else {
            parentId = null;
        }

        UserRecord user = userRepository.findById(ownerId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        if (user.usedBytes() + file.getSize() > user.quotaBytes()) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "Storage quota exceeded");
        }
        diskSafetyService.checkUploadHeadroom(file.getSize());

        String sanitizedName = storagePathService.sanitizeFileName(file.getOriginalFilename());
        String ext = storagePathService.extractSafeExtension(sanitizedName);
        String fileId = UUID.randomUUID().toString();
        String relPath = "files/" + fileId + ext;

        try (ConcurrencyControlService.UploadPermit permit = concurrencyControlService.acquireUploadPermit()) {
            if (parentId != null && !parentId.isBlank()) {
                ensureFolderOwned(ownerId, parentId);
            }
            storagePathService.provisionUserRoot(storageUuid);
            Files.createDirectories(storagePathService.getTempDir());
            Path tempFile = Files.createTempFile(storagePathService.getTempDir(), "nx-up-", ".tmp");
            String sha256;
            long written = 0L;
            boolean quotaReserved = false;
            boolean persisted = false;
            Path target = storagePathService.resolveUserFile(storageUuid, relPath);
            try {
                MessageDigest digest = createSha256();
                try (InputStream in = new DigestInputStream(file.getInputStream(), digest)) {
                    written = Files.copy(in, tempFile, StandardCopyOption.REPLACE_EXISTING);
                }
                if (written > properties.getMaxFileSizeBytes()) {
                    throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "File exceeds maximum allowed size");
                }
                if (!userRepository.tryReserveQuota(ownerId, written)) {
                    throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "Storage quota exceeded");
                }
                quotaReserved = true;
                sha256 = HexFormat.of().formatHex(digest.digest());

                Files.createDirectories(target.getParent());
                try {
                    Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
                }

                String mimeType = detectMimeType(file.getContentType(), sanitizedName);
                Instant now = Instant.now();
                boolean wantsThumb = thumbnailService.supportsThumbnail(mimeType);
                FileItemRecord record = new FileItemRecord(
                        fileId,
                        ownerId,
                        parentId,
                        sanitizedName,
                        false,
                        mimeType,
                        written,
                        relPath,
                        null,
                        wantsThumb ? "PENDING" : "NONE",
                        sha256,
                        wantsThumb || (mimeType != null && mimeType.startsWith("video/")) ? now : null,
                        false,
                        null,
                        null,
                        now,
                        now
                );

                synchronized (parentHierarchyLock) {
                    if (parentId != null && !parentId.isBlank()) {
                        ensureFolderOwned(ownerId, parentId);
                    }
                    fileItemRepository.insert(record);
                    touchFolderAncestors(ownerId, parentId, now);
                }
                persisted = true;
                if (wantsThumb) {
                    thumbnailService.submitThumbnailJob(fileId, storageUuid, relPath);
                }
                auditLogRepository.log(ownerId, email, "FILE_UPLOAD", "FILE", fileId,
                        sanitizedName + " (" + written + " bytes)", ip);
                return record;
            } finally {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException tempCleanupEx) {
                    log.debug("Failed to delete temp upload file {}", tempFile, tempCleanupEx);
                }
                if (!persisted && quotaReserved) {
                    userRepository.releaseQuota(ownerId, written);
                    try {
                        Files.deleteIfExists(target);
                    } catch (IOException targetCleanupEx) {
                        log.debug("Failed to delete rolled-back upload target {}", target, targetCleanupEx);
                    }
                }
            }
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to save uploaded file");
        }
    }

    public UploadSessionRecord initChunkedUpload(
            String ownerId,
            String fileName,
            String mimeType,
            long totalSize,
            int totalChunks,
            String parentId
    ) {
        if (totalSize <= 0 || totalSize > properties.getMaxFileSizeBytes()) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "File size out of allowed bounds");
        }
        long chunkSize = properties.getUploadChunkSizeBytes();
        long maximumChunks = chunkSize <= 0L
                ? 0L
                : (properties.getMaxFileSizeBytes() - 1L) / chunkSize + 1L;
        if (totalChunks < 1 || totalChunks > maximumChunks || totalChunks > totalSize) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid chunk count");
        }
        UserRecord user = userRepository.findById(ownerId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        if (user.usedBytes() + totalSize > user.quotaBytes()) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "Storage quota exceeded");
        }
        diskSafetyService.checkUploadHeadroom(totalSize);
        if (parentId != null && !parentId.isBlank()) {
            ensureFolderOwned(ownerId, parentId);
        } else {
            parentId = null;
        }

        String sanitizedName = storagePathService.sanitizeFileName(fileName);
        String sessionId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        UploadSessionRecord session = new UploadSessionRecord(
                sessionId,
                ownerId,
                parentId,
                sanitizedName,
                detectMimeType(mimeType, sanitizedName),
                totalSize,
                totalChunks,
                "",
                "ACTIVE",
                now,
                now.plus(24, ChronoUnit.HOURS)
        );
        try {
            Files.createDirectories(storagePathService.resolveChunkDir(sessionId));
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to initialize chunk directory");
        }
        uploadSessionRepository.insert(session);
        return session;
    }

    public UploadSessionRecord getUploadSession(String ownerId, String sessionId) {
        return uploadSessionRepository.findByIdAndOwner(sessionId, ownerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Upload session not found"));
    }

    public void cancelUploadSession(String ownerId, String sessionId) {
        UploadSessionRecord session = uploadSessionRepository.findByIdAndOwner(sessionId, ownerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Upload session not found"));
        if ("COMPLETED".equals(session.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "Upload session already completed");
        }
        if ("COMPLETING".equals(session.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "Upload is currently finalizing");
        }
        uploadSessionRepository.updateStatusIfCurrent(sessionId, "ACTIVE", "CANCELLED");
        Path chunkDir = storagePathService.resolveChunkDir(sessionId);
        cleanupChunkDirectory(chunkDir, session.totalChunks());
    }

    public Set<Integer> saveChunk(String ownerId, String sessionId, int index, InputStream data) {
        UploadSessionRecord session = uploadSessionRepository.findByIdAndOwner(sessionId, ownerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Upload session not found"));
        if (!"ACTIVE".equals(session.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "Upload session is no longer active");
        }
        if (index < 0 || index >= session.totalChunks()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Chunk index out of range");
        }

        long maxChunkBytes = Math.max(1L, properties.getUploadChunkSizeBytes());
        long maxAllowedForChunk = Math.min(maxChunkBytes, session.totalSize());

        try (ConcurrencyControlService.UploadPermit permit = concurrencyControlService.acquireUploadPermit()) {
            Path chunkDir = storagePathService.resolveChunkDir(sessionId);
            Files.createDirectories(chunkDir);
            Path tempChunk = Files.createTempFile(chunkDir, "chunk_" + index + "_", ".tmp");
            Path finalChunk = chunkDir.resolve("chunk_" + index + ".part");
            boolean moved = false;
            try {
                long bytesWritten = 0L;
                byte[] buffer = new byte[64 * 1024];
                try (OutputStream out = Files.newOutputStream(tempChunk)) {
                    int read;
                    while ((read = data.read(buffer)) != -1) {
                        bytesWritten += read;
                        if (bytesWritten > maxAllowedForChunk) {
                            throw new ApiException(
                                    HttpStatus.PAYLOAD_TOO_LARGE,
                                    "Chunk exceeds maximum allowed size of " + maxAllowedForChunk + " bytes"
                            );
                        }
                        out.write(buffer, 0, read);
                    }
                }
                if (bytesWritten <= 0) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Chunk body is empty");
                }

                // Re-verify session is still ACTIVE before atomically publishing the .part file.
                UploadSessionRecord prePublish = uploadSessionRepository.findByIdAndOwner(sessionId, ownerId)
                        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Upload session not found"));
                if (!"ACTIVE".equals(prePublish.status())) {
                    throw new ApiException(HttpStatus.CONFLICT, "Upload session is no longer active");
                }

                try {
                    Files.move(tempChunk, finalChunk, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException moveEx) {
                    Files.move(tempChunk, finalChunk, StandardCopyOption.REPLACE_EXISTING);
                }
                moved = true;
            } finally {
                if (!moved) {
                    try {
                        Files.deleteIfExists(tempChunk);
                    } catch (IOException chunkCleanupEx) {
                        log.debug("Failed to delete temp chunk file {}", tempChunk, chunkCleanupEx);
                    }
                }
            }

            // Optimistic CAS loop prevents concurrent chunk PUTs from dropping each other's index.
            for (int attempt = 0; attempt < 16; attempt++) {
                UploadSessionRecord current = uploadSessionRepository.findByIdAndOwner(sessionId, ownerId)
                        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Upload session not found"));
                if (!"ACTIVE".equals(current.status())) {
                    throw new ApiException(HttpStatus.CONFLICT, "Upload session is no longer active");
                }
                Set<Integer> uploaded = parseChunks(current.uploadedChunks());
                if (uploaded.contains(index)) {
                    return uploaded;
                }
                uploaded.add(index);
                String serialized = uploaded.stream().sorted().map(String::valueOf).collect(Collectors.joining(","));
                int updated = uploadSessionRepository.updateUploadedChunksIfActive(
                        sessionId, ownerId, current.uploadedChunks(), serialized
                );
                if (updated == 1) {
                    return uploaded;
                }
            }
            throw new ApiException(HttpStatus.CONFLICT, "Concurrent chunk update conflict; please retry");
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to store upload chunk");
        }
    }

    public FileItemRecord completeChunkedUpload(String ownerId, String storageUuid, String email, String sessionId, String ip) {
        UploadSessionRecord session = uploadSessionRepository.findByIdAndOwner(sessionId, ownerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Upload session not found"));
        if ("COMPLETED".equals(session.status())) {
            // Idempotent replay: return the already-completed file metadata for this sessionId.
            return fileItemRepository.findByIdAndOwner(sessionId, ownerId)
                    .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "Upload session already completed"));
        }
        if (!"ACTIVE".equals(session.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "Upload session already completed or expired");
        }

        Set<Integer> uploaded = parseChunks(session.uploadedChunks());
        if (uploaded.size() != session.totalChunks()) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Missing chunks: uploaded " + uploaded.size() + " of " + session.totalChunks());
        }

        // Reuse sessionId as fileId so replayed /complete requests resolve deterministically without schema changes.
        String fileId = sessionId;
        String ext = storagePathService.extractSafeExtension(session.fileName());
        String relPath = "files/" + fileId + ext;

        Path chunkDir = storagePathService.resolveChunkDir(sessionId);
        Path stagingFile = null;
        Path target = null;
        boolean movedToTarget = false;
        boolean quotaReserved = false;
        long reservedBytes = 0L;
        boolean completed = false;
        boolean claimedSession = false;

        try (ConcurrencyControlService.UploadPermit permit = concurrencyControlService.acquireUploadPermit()) {
            // Atomically claim ACTIVE -> COMPLETING so concurrent /complete requests cannot race.
            if (uploadSessionRepository.claimForCompletion(sessionId, ownerId) != 1) {
                UploadSessionRecord latest = uploadSessionRepository.findByIdAndOwner(sessionId, ownerId).orElse(null);
                if (latest != null && "COMPLETED".equals(latest.status())) {
                    return fileItemRepository.findByIdAndOwner(sessionId, ownerId)
                            .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "Upload session already completed"));
                }
                throw new ApiException(HttpStatus.CONFLICT, "Upload session is already completing, completed, or expired");
            }
            claimedSession = true;
            long lastLeaseRenewMs = System.currentTimeMillis();
            if (session.parentId() != null && !session.parentId().isBlank()) {
                ensureFolderOwned(ownerId, session.parentId());
            }
            storagePathService.provisionUserRoot(storageUuid);
            Files.createDirectories(storagePathService.getTempDir());

            // Verify every chunk file exists and the staged size matches the declared total.
            long chunkBytes = 0L;
            for (int i = 0; i < session.totalChunks(); i++) {
                Path part = chunkDir.resolve("chunk_" + i + ".part");
                if (!Files.isRegularFile(part)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Missing chunk file at index " + i);
                }
                long partSize = Files.size(part);
                if (partSize <= 0L || partSize > properties.getMaxFileSizeBytes() - chunkBytes) {
                    throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "Uploaded chunks exceed maximum allowed size");
                }
                chunkBytes += partSize;
            }
            if (chunkBytes != session.totalSize()) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "Uploaded chunk sizes do not match the declared total size"
                );
            }

            diskSafetyService.checkUploadHeadroom(chunkBytes);
            stagingFile = Files.createTempFile(storagePathService.getTempDir(), "nx-asm-", ".tmp");
            MessageDigest digest = createSha256();
            long totalBytes = 0L;
            byte[] buffer = new byte[64 * 1024];

            try (OutputStream out = Files.newOutputStream(stagingFile)) {
                for (int i = 0; i < session.totalChunks(); i++) {
                    long nowMs = System.currentTimeMillis();
                    if (nowMs - lastLeaseRenewMs >= 30_000L) {
                        if (uploadSessionRepository.renewCompletionLease(sessionId, ownerId) != 1) {
                            throw new ApiException(HttpStatus.CONFLICT, "Upload session lease lost during assembly");
                        }
                        lastLeaseRenewMs = nowMs;
                    }
                    Path part = chunkDir.resolve("chunk_" + i + ".part");
                    try (InputStream in = Files.newInputStream(part)) {
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            totalBytes += read;
                            if (totalBytes > properties.getMaxFileSizeBytes()) {
                                throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "Assembled file exceeds maximum allowed size");
                            }
                            out.write(buffer, 0, read);
                            digest.update(buffer, 0, read);
                        }
                    }
                }
            }

            if (totalBytes != session.totalSize()) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "Assembled size mismatch: expected " + session.totalSize() + " bytes, got " + totalBytes + " bytes"
                );
            }

            // Check disk headroom and atomically reserve quota before finalizing the assembled file.
            diskSafetyService.checkStorageHeadroom(totalBytes);
            if (!userRepository.tryReserveQuota(ownerId, totalBytes)) {
                throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "Storage quota exceeded");
            }
            quotaReserved = true;
            reservedBytes = totalBytes;

            target = storagePathService.resolveUserFile(storageUuid, relPath);
            Files.createDirectories(target.getParent());
            try {
                Files.move(stagingFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(stagingFile, target, StandardCopyOption.REPLACE_EXISTING);
            }
            movedToTarget = true;

            String safeMimeType = detectMimeType(session.mimeType(), session.fileName());
            boolean wantsThumb = thumbnailService.supportsThumbnail(safeMimeType);
            Instant now = Instant.now();
            FileItemRecord record = new FileItemRecord(
                    fileId,
                    ownerId,
                    session.parentId(),
                    session.fileName(),
                    false,
                    safeMimeType,
                    totalBytes,
                    relPath,
                    null,
                    wantsThumb ? "PENDING" : "NONE",
                    HexFormat.of().formatHex(digest.digest()),
                    wantsThumb || (safeMimeType != null && safeMimeType.startsWith("video/")) ? now : null,
                    false,
                    null,
                    null,
                    now,
                    now
            );

            synchronized (parentHierarchyLock) {
                if (session.parentId() != null && !session.parentId().isBlank()) {
                    ensureFolderOwned(ownerId, session.parentId());
                }
                fileItemRepository.insert(record);
                touchFolderAncestors(ownerId, session.parentId(), now);
            }
            uploadSessionRepository.updateStatusIfCurrent(sessionId, "COMPLETING", "COMPLETED");
            completed = true;
            if (wantsThumb) {
                thumbnailService.submitThumbnailJob(fileId, storageUuid, relPath);
            }
            auditLogRepository.log(ownerId, email, "FILE_UPLOAD_CHUNKED", "FILE", fileId,
                    session.fileName() + " (" + totalBytes + " bytes)", ip);
            return record;
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to assemble chunked upload");
        } finally {
            if (stagingFile != null && !movedToTarget) {
                try {
                    Files.deleteIfExists(stagingFile);
                } catch (IOException stagingCleanupEx) {
                    log.debug("Failed to delete staging file {}", stagingFile, stagingCleanupEx);
                }
            }
            if (target != null && movedToTarget && !completed) {
                try {
                    Files.deleteIfExists(target);
                } catch (IOException targetCleanupEx) {
                    log.debug("Failed to delete rolled-back assembled file {}", target, targetCleanupEx);
                }
            }
            if (quotaReserved && !completed) {
                userRepository.releaseQuota(ownerId, reservedBytes);
            }
            if (claimedSession) {
                if (!completed) {
                    uploadSessionRepository.updateStatusIfCurrent(sessionId, "COMPLETING", "FAILED");
                }
                cleanupChunkDirectory(chunkDir, session.totalChunks());
            }
        }
    }

    private void cleanupChunkDirectory(Path chunkDir, int totalChunks) {
        for (int i = 0; i < totalChunks; i++) {
            try {
                Files.deleteIfExists(chunkDir.resolve("chunk_" + i + ".part"));
            } catch (IOException ignored) {
            }
        }
        try {
            if (Files.isDirectory(chunkDir)) {
                try (var stream = Files.list(chunkDir)) {
                    stream.forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
                }
            }
            Files.deleteIfExists(chunkDir);
        } catch (IOException ignored) {
        }
    }

    public FileItemRecord getOwnedItem(String ownerId, String fileId) {
        return fileItemRepository.findByIdAndOwner(fileId, ownerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "File not found"));
    }

    public FileItemRecord updateItem(
            String ownerId,
            String email,
            String fileId,
            String newName,
            String newParentId,
            boolean moveToRoot,
            String ip
    ) {
        FileItemRecord existing = getOwnedItem(ownerId, fileId);
        String name = (newName != null && !newName.isBlank())
                ? storagePathService.sanitizeFileName(newName)
                : existing.name();

        String parentId = existing.parentId();
        if (moveToRoot) {
            parentId = null;
        } else if (newParentId != null && !newParentId.isBlank()) {
            ensureFolderOwned(ownerId, newParentId);
            if (existing.folder()) {
                if (newParentId.equals(existing.id())) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Cannot move a folder into itself");
                }
                if (isDescendantFolder(ownerId, existing.id(), newParentId)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Cannot move a folder into one of its descendants");
                }
            }
            parentId = newParentId;
        }

        fileItemRepository.updateNameAndParent(fileId, ownerId, name, parentId);
        Instant modifiedAt = Instant.now();
        touchFolderAncestors(ownerId, existing.parentId(), modifiedAt);
        touchFolderAncestors(ownerId, parentId, modifiedAt);
        auditLogRepository.log(ownerId, email, "FILE_UPDATE", existing.folder() ? "FOLDER" : "FILE",
                fileId, "name=" + name, ip);
        return getOwnedItem(ownerId, fileId);
    }

    @Transactional
    public void deleteItem(String ownerId, String storageUuid, String email, String fileId, boolean permanent, String ip) {
        synchronized (parentHierarchyLock) {
            FileItemRecord item = getOwnedItem(ownerId, fileId);
            if (!permanent) {
                if (!item.trashed()) {
                    Instant now = Instant.now();
                    fileItemRepository.setTrashed(fileId, ownerId, true, null, now);
                    if (item.folder()) {
                        trashDescendantsRecursively(ownerId, item.id(), item.id(), now);
                    }
                    touchFolderAncestors(ownerId, item.parentId(), now);
                }
                auditLogRepository.log(ownerId, email, "FILE_TRASH", item.folder() ? "FOLDER" : "FILE",
                        fileId, item.name(), ip);
                return;
            }
            deleteTreeAtomically(ownerId, storageUuid, item);
            touchFolderAncestors(ownerId, item.parentId(), Instant.now());
            // Reconcile used_bytes from authoritative DB state after permanent delete.
            userRepository.setUsedBytes(ownerId, fileItemRepository.sumFileBytesByOwner(ownerId));
            auditLogRepository.log(ownerId, email, "FILE_DELETE_PERMANENT", item.folder() ? "FOLDER" : "FILE",
                    fileId, item.name(), ip);
        }
    }

    private record CopyPlanEntry(
            FileItemRecord source,
            String newId,
            String destParentId,
            String destName,
            Path srcPath,
            Path srcThumbPath
    ) {}

    @Transactional
    public FileItemRecord copyItem(
            String ownerId,
            String storageUuid,
            String email,
            String fileId,
            String targetParentId,
            boolean copyToRoot,
            String requestedName,
            String ip
    ) {
        FileItemRecord source = getOwnedItem(ownerId, fileId);
        if (source.trashed()) {
            throw new ApiException(HttpStatus.CONFLICT, "Cannot copy an item while it is in trash");
        }

        String destParentId = source.parentId();
        if (copyToRoot) {
            destParentId = null;
        } else if (targetParentId != null && !targetParentId.isBlank()) {
            ensureFolderOwned(ownerId, targetParentId);
            if (source.folder()) {
                if (targetParentId.equals(source.id())) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Cannot copy a folder into itself");
                }
                if (isDescendantFolder(ownerId, source.id(), targetParentId)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Cannot copy a folder into one of its descendants");
                }
            }
            destParentId = targetParentId;
        }

        boolean sameParent = Objects.equals(destParentId, source.parentId());
        String copyName = (requestedName != null && !requestedName.isBlank())
                ? storagePathService.sanitizeFileName(requestedName)
                : (sameParent ? makeCopyName(source.name(), source.folder()) : source.name());

        // Preflight the entire tree (existence, total byte size, item count, cycles) before writing anything.
        List<CopyPlanEntry> plan = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        long totalBytes = buildCopyPlan(ownerId, storageUuid, source, destParentId, copyName, plan, visited);

        if (totalBytes > 0) {
            diskSafetyService.checkUploadHeadroom(totalBytes);
            if (!userRepository.tryReserveQuota(ownerId, totalBytes)) {
                throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "Storage quota exceeded");
            }
        }

        List<Path> createdDiskPaths = new ArrayList<>();
        boolean committed = false;
        Instant now = Instant.now();
        FileItemRecord rootCopy = null;

        try {
            for (CopyPlanEntry entry : plan) {
                FileItemRecord src = entry.source();
                if (src.folder()) {
                    FileItemRecord folderCopy = new FileItemRecord(
                            entry.newId(), ownerId, entry.destParentId(), entry.destName(), true, null, 0L,
                            null, null, "NONE", null, null, false, null, null, now, now
                    );
                    fileItemRepository.insert(folderCopy);
                    if (rootCopy == null) {
                        rootCopy = folderCopy;
                    }
                    continue;
                }

                String ext = storagePathService.extractSafeExtension(entry.destName());
                String newRelPath = "files/" + entry.newId() + ext;
                Path destPath = storagePathService.resolveUserFile(storageUuid, newRelPath);
                Files.createDirectories(destPath.getParent());
                Files.copy(entry.srcPath(), destPath, StandardCopyOption.REPLACE_EXISTING);
                createdDiskPaths.add(destPath);

                String newThumbRelPath = null;
                String newThumbStatus = src.thumbnailStatus();
                if (entry.srcThumbPath() != null && Files.exists(entry.srcThumbPath())) {
                    newThumbRelPath = "thumbs/" + entry.newId() + ".jpg";
                    Path destThumbPath = storagePathService.resolveUserFile(storageUuid, newThumbRelPath);
                    Files.createDirectories(destThumbPath.getParent());
                    Files.copy(entry.srcThumbPath(), destThumbPath, StandardCopyOption.REPLACE_EXISTING);
                    createdDiskPaths.add(destThumbPath);
                } else if (src.thumbnailRelPath() != null) {
                    newThumbStatus = "NONE";
                }

                FileItemRecord fileCopy = new FileItemRecord(
                        entry.newId(),
                        ownerId,
                        entry.destParentId(),
                        entry.destName(),
                        false,
                        src.mimeType(),
                        src.sizeBytes(),
                        newRelPath,
                        newThumbRelPath,
                        newThumbStatus,
                        src.sha256(),
                        src.takenAt(),
                        false,
                        null,
                        null,
                        now,
                        now
                );
                fileItemRepository.insert(fileCopy);
                if (rootCopy == null) {
                    rootCopy = fileCopy;
                }
            }

            touchFolderAncestors(ownerId, destParentId, now);
            auditLogRepository.log(ownerId, email, source.folder() ? "FOLDER_COPY" : "FILE_COPY",
                    source.folder() ? "FOLDER" : "FILE", rootCopy.id(),
                    "from=" + source.id() + ", name=" + rootCopy.name() + ", items=" + plan.size(), ip);
            committed = true;
            return rootCopy;
        } catch (ApiException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.error("Recursive copy failed for item {} (owner {}); rolling back {} created blobs",
                    source.id(), ownerId, createdDiskPaths.size(), e);
            if (e instanceof ApiException apiEx) {
                throw apiEx;
            }
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to duplicate item; all changes were rolled back");
        } finally {
            if (!committed) {
                for (Path created : createdDiskPaths) {
                    try {
                        Files.deleteIfExists(created);
                    } catch (IOException cleanupEx) {
                        log.warn("Failed to roll back copied blob {}: {}", created, cleanupEx.getMessage());
                    }
                }
                if (totalBytes > 0) {
                    userRepository.releaseQuota(ownerId, totalBytes);
                }
            }
        }
    }

    private long buildCopyPlan(
            String ownerId,
            String storageUuid,
            FileItemRecord source,
            String destParentId,
            String destName,
            List<CopyPlanEntry> plan,
            Set<String> visited
    ) {
        if (!visited.add(source.id())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Folder hierarchy contains a cycle");
        }
        String newId = UUID.randomUUID().toString();
        if (source.folder()) {
            plan.add(new CopyPlanEntry(source, newId, destParentId, destName, null, null));
            long totalBytes = 0L;
            List<FileItemRecord> children = fileItemRepository.findChildren(ownerId, source.id());
            for (FileItemRecord child : children) {
                if (!child.trashed()) {
                    totalBytes += buildCopyPlan(ownerId, storageUuid, child, newId, child.name(), plan, visited);
                }
            }
            return totalBytes;
        }

        if (source.storageRelPath() == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Source file has no stored data: " + source.name());
        }
        Path srcPath = storagePathService.resolveUserFile(storageUuid, source.storageRelPath());
        if (!Files.exists(srcPath)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Source file missing on disk: " + source.name());
        }
        Path srcThumb = source.thumbnailRelPath() != null
                ? storagePathService.resolveUserFile(storageUuid, source.thumbnailRelPath())
                : null;
        plan.add(new CopyPlanEntry(source, newId, destParentId, destName, srcPath, srcThumb));
        return Math.max(0L, source.sizeBytes());
    }

    private String makeCopyName(String originalName, boolean folder) {
        if (folder) {
            return originalName + " (copy)";
        }
        int dot = originalName.lastIndexOf('.');
        if (dot > 0 && dot < originalName.length() - 1) {
            return originalName.substring(0, dot) + " (copy)" + originalName.substring(dot);
        }
        return originalName + " (copy)";
    }

    private void trashDescendantsRecursively(String ownerId, String currentParentId, String rootTrashedFolderId, Instant timestamp) {
        List<FileItemRecord> children = fileItemRepository.findChildren(ownerId, currentParentId);
        for (FileItemRecord child : children) {
            if (!child.trashed()) {
                fileItemRepository.setTrashed(child.id(), ownerId, true, rootTrashedFolderId, timestamp);
            }
            if (child.folder()) {
                trashDescendantsRecursively(ownerId, child.id(), rootTrashedFolderId, timestamp);
            }
        }
    }

    private record QuarantinedArtifact(Path originalPath, Path quarantinedPath, String fileId) {}

    private void deleteTreeAtomically(String ownerId, String storageUuid, FileItemRecord root) {
        // 1. Collect all descendants up front (files first, folders post-order deepest-first).
        List<FileItemRecord> filesToDelete = new ArrayList<>();
        List<FileItemRecord> foldersPostOrder = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        collectDeletePlan(ownerId, root, filesToDelete, foldersPostOrder, visited);

        // 2. Quarantine every disk artifact before touching any DB row.
        Path batchDir = storagePathService.getTempDir()
                .resolve("delete-quarantine")
                .resolve(UUID.randomUUID().toString());
        List<QuarantinedArtifact> quarantined = new ArrayList<>();
        boolean dbDeleted = false;
        boolean syncRegistered = false;

        try {
            for (FileItemRecord file : filesToDelete) {
                if (file.thumbnailRelPath() != null) {
                    Path thumbPath = storagePathService.resolveUserFile(storageUuid, file.thumbnailRelPath());
                    if (Files.exists(thumbPath)) {
                        Files.createDirectories(batchDir);
                        Path qThumb = batchDir.resolve(file.id() + ".thumb.del");
                        moveReplacing(thumbPath, qThumb);
                        quarantined.add(new QuarantinedArtifact(thumbPath, qThumb, file.id()));
                    }
                }
                if (file.storageRelPath() != null) {
                    Path filePath = storagePathService.resolveUserFile(storageUuid, file.storageRelPath());
                    if (Files.exists(filePath)) {
                        Files.createDirectories(batchDir);
                        Path qFile = batchDir.resolve(file.id() + ".file.del");
                        moveReplacing(filePath, qFile);
                        quarantined.add(new QuarantinedArtifact(filePath, qFile, file.id()));
                    }
                }
            }

            // 3. Delete all DB rows only after all disk artifacts are safely quarantined.
            for (FileItemRecord file : filesToDelete) {
                fileItemRepository.deleteByIdAndOwner(file.id(), ownerId);
            }
            for (FileItemRecord folder : foldersPostOrder) {
                fileItemRepository.deleteByIdAndOwner(folder.id(), ownerId);
            }
            dbDeleted = true;

            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                final List<QuarantinedArtifact> txArtifacts = List.copyOf(quarantined);
                final Path txBatchDir = batchDir;
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status == STATUS_COMMITTED) {
                            for (QuarantinedArtifact qa : txArtifacts) {
                                purgeQuarantinedQuietly(qa.quarantinedPath(), qa.fileId());
                            }
                        } else {
                            for (int i = txArtifacts.size() - 1; i >= 0; i--) {
                                QuarantinedArtifact qa = txArtifacts.get(i);
                                restoreQuarantinedQuietly(qa.quarantinedPath(), qa.originalPath());
                            }
                        }
                        try {
                            if (Files.isDirectory(txBatchDir)) {
                                Files.deleteIfExists(txBatchDir);
                            }
                        } catch (IOException ignoredDirEx) {
                            log.debug("Could not remove quarantine batch dir {}", txBatchDir, ignoredDirEx);
                        }
                    }
                });
                syncRegistered = true;
            }
        } catch (IOException e) {
            log.error("Failed to quarantine artifacts during permanent delete of {} (owner {})",
                    root.id(), ownerId, e);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Failed to delete stored files from disk; no data was removed. Please retry.");
        } catch (RuntimeException e) {
            log.error("Runtime/database failure during permanent delete of {} (owner {}); restoring {} quarantined artifacts",
                    root.id(), ownerId, quarantined.size(), e);
            throw e;
        } finally {
            if (!syncRegistered) {
                if (!dbDeleted) {
                    for (int i = quarantined.size() - 1; i >= 0; i--) {
                        QuarantinedArtifact qa = quarantined.get(i);
                        restoreQuarantinedQuietly(qa.quarantinedPath(), qa.originalPath());
                    }
                } else {
                    for (QuarantinedArtifact qa : quarantined) {
                        purgeQuarantinedQuietly(qa.quarantinedPath(), qa.fileId());
                    }
                }
                try {
                    if (Files.isDirectory(batchDir)) {
                        Files.deleteIfExists(batchDir);
                    }
                } catch (IOException ignoredDirEx) {
                    log.debug("Could not remove quarantine batch dir {}", batchDir, ignoredDirEx);
                }
            }
        }
    }

    private void collectDeletePlan(
            String ownerId,
            FileItemRecord current,
            List<FileItemRecord> filesToDelete,
            List<FileItemRecord> foldersPostOrder,
            Set<String> visited
    ) {
        if (!visited.add(current.id())) {
            return;
        }
        if (current.folder()) {
            List<FileItemRecord> children = fileItemRepository.findChildren(ownerId, current.id());
            for (FileItemRecord child : children) {
                collectDeletePlan(ownerId, child, filesToDelete, foldersPostOrder, visited);
            }
            foldersPostOrder.add(current);
        } else {
            filesToDelete.add(current);
        }
    }

    private void moveReplacing(Path source, Path destination) throws IOException {
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void restoreQuarantinedQuietly(Path quarantined, Path original) {
        if (quarantined == null || original == null || !Files.exists(quarantined)) {
            return;
        }
        try {
            Files.createDirectories(original.getParent());
            moveReplacing(quarantined, original);
        } catch (IOException restoreEx) {
            log.error("Failed to restore quarantined artifact {} back to {}", quarantined, original, restoreEx);
        }
    }

    private void purgeQuarantinedQuietly(Path quarantined, String fileId) {
        if (quarantined == null) {
            return;
        }
        try {
            Files.deleteIfExists(quarantined);
        } catch (IOException purgeEx) {
            log.warn("Deleted DB record for file {} but failed to purge quarantined artifact {}; remove during cleanup",
                    fileId, quarantined, purgeEx);
        }
    }

    public FileItemRecord restoreItem(String ownerId, String email, String fileId, String ip) {
        FileItemRecord item = getOwnedItem(ownerId, fileId);
        // Prevent restoring an item whose ancestor folder is still in trash.
        String currentParentId = item.parentId();
        Set<String> visited = new HashSet<>();
        while (currentParentId != null && !currentParentId.isBlank() && visited.add(currentParentId)) {
            Optional<FileItemRecord> ancestorOpt = fileItemRepository.findByIdAndOwner(currentParentId, ownerId);
            if (ancestorOpt.isEmpty()) {
                break;
            }
            FileItemRecord ancestor = ancestorOpt.get();
            if (ancestor.trashed()) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "Cannot restore \"" + item.name() + "\" because parent folder \"" + ancestor.name()
                                + "\" is still in trash. Restore the parent folder first."
                );
            }
            currentParentId = ancestor.parentId();
        }
        Instant now = Instant.now();
        fileItemRepository.setTrashed(fileId, ownerId, false, null, now);
        if (item.folder()) {
            fileItemRepository.restoreChildrenTrashedByParent(fileId, ownerId, now);
        }
        touchFolderAncestors(ownerId, item.parentId(), now);
        auditLogRepository.log(ownerId, email, "FILE_RESTORE", item.folder() ? "FOLDER" : "FILE",
                fileId, item.name(), ip);
        return getOwnedItem(ownerId, fileId);
    }

    private boolean isDescendantFolder(String ownerId, String sourceFolderId, String targetFolderId) {
        String currentId = targetFolderId;
        Set<String> visited = new HashSet<>();
        while (currentId != null && visited.add(currentId)) {
            if (currentId.equals(sourceFolderId)) {
                return true;
            }
            Optional<String> nextParent = fileItemRepository.findParentIdByIdAndOwner(currentId, ownerId);
            if (nextParent.isEmpty()) {
                return false;
            }
            currentId = nextParent.get();
        }
        return false;
    }

    public List<FileItemRecord> listPhotos(String ownerId, int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), 120);
        int safePage = Math.max(page, 0);
        return fileItemRepository.listMediaTimeline(ownerId, safeSize, safePage * safeSize);
    }

    public List<FileItemRecord> listAudio(String ownerId, int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), 120);
        int safePage = Math.max(page, 0);
        return fileItemRepository.listAudioTimeline(ownerId, safeSize, safePage * safeSize);
    }

    private void ensureFolderOwned(String ownerId, String folderId) {
        FileItemRecord folder = fileItemRepository.findByIdAndOwner(folderId, ownerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Target folder not found"));
        if (!folder.folder()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Target parent is not a folder");
        }
        if (folder.trashed()) {
            throw new ApiException(HttpStatus.CONFLICT, "Target folder is in trash. Restore it first.");
        }
    }

    private Set<Integer> parseChunks(String raw) {
        if (raw == null || raw.isBlank()) {
            return new HashSet<>();
        }
        return Arrays.stream(raw.split(","))
                .filter(s -> !s.isBlank())
                .map(Integer::parseInt)
                .collect(Collectors.toCollection(HashSet::new));
    }

    private MessageDigest createSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static final Set<String> SAFE_INLINE_MIME_TYPES = Set.of(
            "image/jpeg",
            "image/png",
            "image/gif",
            "image/webp",
            "image/bmp",
            "video/mp4",
            "video/webm",
            "video/quicktime",
            "audio/mpeg",
            "audio/mp4",
            "audio/ogg",
            "audio/wav",
            "application/pdf",
            "text/plain"
    );

    private static final Set<String> ACTIVE_CONTENT_EXTENSIONS = Set.of(
            ".svg", ".svgz", ".html", ".htm", ".xhtml", ".xml",
            ".js", ".mjs", ".cjs", ".css", ".jsp", ".php", ".sh", ".bat"
    );

    public static boolean isSafeForInline(String mimeType, String fileName) {
        if (mimeType == null || !SAFE_INLINE_MIME_TYPES.contains(mimeType.toLowerCase(Locale.ROOT))) {
            return false;
        }
        if (fileName != null) {
            String lower = fileName.toLowerCase(Locale.ROOT);
            for (String ext : ACTIVE_CONTENT_EXTENSIONS) {
                if (lower.endsWith(ext)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Derives MIME type strictly from an allowlist of extensions rather than trusting
     * client-supplied Content-Type headers, preventing stored active-content attacks (SVG/HTML/JS).
     */
    private String detectMimeType(String provided, String fileName) {
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        for (String dangerous : ACTIVE_CONTENT_EXTENSIONS) {
            if (lower.endsWith(dangerous)) {
                return "application/octet-stream";
            }
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".bmp")) return "image/bmp";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        if (lower.endsWith(".ogg")) return "audio/ogg";
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".txt") || lower.endsWith(".md")) return "text/plain";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".zip")) return "application/zip";
        return "application/octet-stream";
    }
}
