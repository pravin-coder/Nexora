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

    private final NexoraProperties properties;
    private final FileItemRepository fileItemRepository;
    private final UserRepository userRepository;
    private final UploadSessionRepository uploadSessionRepository;
    private final AuditLogRepository auditLogRepository;
    private final StoragePathService storagePathService;
    private final ConcurrencyControlService concurrencyControlService;
    private final ThumbnailService thumbnailService;

    public FileService(
            NexoraProperties properties,
            FileItemRepository fileItemRepository,
            UserRepository userRepository,
            UploadSessionRepository uploadSessionRepository,
            AuditLogRepository auditLogRepository,
            StoragePathService storagePathService,
            ConcurrencyControlService concurrencyControlService,
            ThumbnailService thumbnailService
    ) {
        this.properties = properties;
        this.fileItemRepository = fileItemRepository;
        this.userRepository = userRepository;
        this.uploadSessionRepository = uploadSessionRepository;
        this.auditLogRepository = auditLogRepository;
        this.storagePathService = storagePathService;
        this.concurrencyControlService = concurrencyControlService;
        this.thumbnailService = thumbnailService;
    }

    public List<FileItemRecord> list(String ownerId, String parentId, boolean trashed, String search) {
        if (search != null && !search.isBlank()) {
            return fileItemRepository.searchByName(ownerId, search);
        }
        if (parentId != null && !parentId.isBlank()) {
            ensureFolderOwned(ownerId, parentId);
            return fileItemRepository.listByParent(ownerId, parentId, trashed);
        }
        return fileItemRepository.listByParent(ownerId, null, trashed);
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

        String sanitizedName = storagePathService.sanitizeFileName(file.getOriginalFilename());
        String ext = storagePathService.extractSafeExtension(sanitizedName);
        String fileId = UUID.randomUUID().toString();
        String relPath = "files/" + fileId + ext;

        try (ConcurrencyControlService.UploadPermit permit = concurrencyControlService.acquireUploadPermit()) {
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

                fileItemRepository.insert(record);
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
        if (totalChunks < 1 || totalChunks > 2000) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid chunk count");
        }
        UserRecord user = userRepository.findById(ownerId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        if (user.usedBytes() + totalSize > user.quotaBytes()) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "Storage quota exceeded");
        }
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
            storagePathService.provisionUserRoot(storageUuid);
            Files.createDirectories(storagePathService.getTempDir());

            // Verify every chunk file exists on disk before assembling.
            for (int i = 0; i < session.totalChunks(); i++) {
                Path part = chunkDir.resolve("chunk_" + i + ".part");
                if (!Files.isRegularFile(part)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Missing chunk file at index " + i);
                }
            }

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

            // Atomically reserve quota before finalizing the assembled file.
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

            fileItemRepository.insert(record);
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
        auditLogRepository.log(ownerId, email, "FILE_UPDATE", existing.folder() ? "FOLDER" : "FILE",
                fileId, "name=" + name, ip);
        return getOwnedItem(ownerId, fileId);
    }

    public void deleteItem(String ownerId, String storageUuid, String email, String fileId, boolean permanent, String ip) {
        FileItemRecord item = getOwnedItem(ownerId, fileId);
        if (!permanent) {
            if (!item.trashed()) {
                Instant now = Instant.now();
                fileItemRepository.setTrashed(fileId, ownerId, true, null, now);
                if (item.folder()) {
                    trashDescendantsRecursively(ownerId, item.id(), item.id(), now);
                }
            }
            auditLogRepository.log(ownerId, email, "FILE_TRASH", item.folder() ? "FOLDER" : "FILE",
                    fileId, item.name(), ip);
            return;
        }
        deleteRecursively(ownerId, storageUuid, item);
        auditLogRepository.log(ownerId, email, "FILE_DELETE_PERMANENT", item.folder() ? "FOLDER" : "FILE",
                fileId, item.name(), ip);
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

    private void deleteRecursively(String ownerId, String storageUuid, FileItemRecord item) {
        if (item.folder()) {
            List<FileItemRecord> children = fileItemRepository.findChildren(ownerId, item.id());
            for (FileItemRecord child : children) {
                deleteRecursively(ownerId, storageUuid, child);
            }
            fileItemRepository.deleteByIdAndOwner(item.id(), ownerId);
            return;
        }

        // Quarantine disk artifacts first so a failed DB delete can roll them back without stranding state.
        Path quarantineDir = storagePathService.getTempDir().resolve("delete-quarantine");
        Path filePath = item.storageRelPath() != null
                ? storagePathService.resolveUserFile(storageUuid, item.storageRelPath())
                : null;
        Path thumbPath = item.thumbnailRelPath() != null
                ? storagePathService.resolveUserFile(storageUuid, item.thumbnailRelPath())
                : null;
        Path quarantinedFile = null;
        Path quarantinedThumb = null;
        boolean dbDeleted = false;

        try {
            if (thumbPath != null && Files.exists(thumbPath)) {
                Files.createDirectories(quarantineDir);
                quarantinedThumb = quarantineDir.resolve(item.id() + ".thumb.del");
                moveReplacing(thumbPath, quarantinedThumb);
            }
            if (filePath != null && Files.exists(filePath)) {
                Files.createDirectories(quarantineDir);
                quarantinedFile = quarantineDir.resolve(item.id() + ".file.del");
                moveReplacing(filePath, quarantinedFile);
            }

            int deleted = fileItemRepository.deleteByIdAndOwner(item.id(), ownerId);
            dbDeleted = true;
            if (deleted == 1) {
                userRepository.releaseQuota(ownerId, item.sizeBytes());
            } else {
                log.debug("File {} (owner {}) was already deleted concurrently; skipping quota release", item.id(), ownerId);
            }
        } catch (IOException e) {
            log.error("Failed to quarantine stored artifacts for file {} (owner {})", item.id(), ownerId, e);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Failed to delete stored file from disk; please retry");
        } finally {
            if (!dbDeleted) {
                restoreQuarantinedQuietly(quarantinedFile, filePath);
                restoreQuarantinedQuietly(quarantinedThumb, thumbPath);
            } else {
                purgeQuarantinedQuietly(quarantinedFile, item.id());
                purgeQuarantinedQuietly(quarantinedThumb, item.id());
            }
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

    private void ensureFolderOwned(String ownerId, String folderId) {
        FileItemRecord folder = fileItemRepository.findByIdAndOwner(folderId, ownerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Target folder not found"));
        if (!folder.folder()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Target parent is not a folder");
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
