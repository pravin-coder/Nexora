package com.nexora.service;

import com.nexora.config.NexoraProperties;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

@Service
public class StoragePathService {
    private final Path storageRoot;
    private final Path tempDir;

    public StoragePathService(NexoraProperties properties) {
        this.storageRoot = Path.of(properties.getStorageRoot()).toAbsolutePath().normalize();
        this.tempDir = Path.of(properties.getTempDir()).toAbsolutePath().normalize();
    }

    public void ensureBaseDirectories() {
        try {
            Files.createDirectories(storageRoot);
            Files.createDirectories(tempDir);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to initialize storage directories", e);
        }
    }

    public Path getStorageRoot() {
        return storageRoot;
    }

    public Path getTempDir() {
        return tempDir;
    }

    public Path provisionUserRoot(String storageUuid) {
        validateUuid(storageUuid);
        Path userRoot = resolveUserRoot(storageUuid);
        try {
            Files.createDirectories(userRoot.resolve("files"));
            Files.createDirectories(userRoot.resolve("thumbs"));
            return userRoot;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to provision user storage directory", e);
        }
    }

    public Path resolveUserRoot(String storageUuid) {
        validateUuid(storageUuid);
        Path rootNormalized = storageRoot.toAbsolutePath().normalize();
        Path candidate = rootNormalized.resolve("u_" + storageUuid).normalize();
        if (!candidate.startsWith(rootNormalized)) {
            throw new SecurityException("Resolved user root escapes STORAGE_ROOT");
        }
        return candidate;
    }

    /**
     * Resolves a relative path strictly inside the user's isolated u_<uuid> folder.
     * Blocks '..', absolute paths, null bytes, and symlinks pointing outside the user root.
     */
    public Path resolveUserFile(String storageUuid, String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new SecurityException("Empty relative storage path");
        }
        if (relativePath.indexOf('\0') >= 0) {
            throw new SecurityException("Null byte detected in path");
        }
        if (relativePath.startsWith("/") || relativePath.startsWith("\\") || relativePath.matches("^[A-Za-z]:.*")) {
            throw new SecurityException("Absolute paths are forbidden");
        }
        if (relativePath.contains("..")) {
            throw new SecurityException("Path traversal sequence detected");
        }

        Path userRoot = resolveUserRoot(storageUuid);
        Path candidate = userRoot.resolve(relativePath).normalize();
        if (!candidate.startsWith(userRoot)) {
            throw new SecurityException("Path escapes user storage root");
        }

        if (Files.exists(userRoot) && Files.exists(candidate)) {
            try {
                Path realUserRoot = userRoot.toRealPath();
                Path realCandidate = candidate.toRealPath();
                if (!realCandidate.startsWith(realUserRoot)) {
                    throw new SecurityException("Symlink escapes user storage root");
                }
            } catch (IOException e) {
                throw new SecurityException("Unable to canonicalize path", e);
            }
        }
        return candidate;
    }

    public Path resolveChunkDir(String sessionId) {
        validateUuid(sessionId);
        Path base = tempDir.resolve("chunks").normalize();
        Path candidate = base.resolve(sessionId).normalize();
        if (!candidate.startsWith(base)) {
            throw new SecurityException("Chunk directory escapes TEMP_DIR");
        }
        return candidate;
    }

    public String sanitizeFileName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new SecurityException("Filename must not be empty");
        }
        String name = rawName.trim();
        if (name.indexOf('\0') >= 0) {
            throw new SecurityException("Null byte detected in filename");
        }
        // Strip any directory components sent by clients
        int lastSlash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (lastSlash >= 0) {
            name = name.substring(lastSlash + 1);
        }
        name = name.replaceAll("[\\r\\n\\t]", "").trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            throw new SecurityException("Invalid filename");
        }
        if (name.length() > 200) {
            int dot = name.lastIndexOf('.');
            if (dot > 0 && name.length() - dot <= 16) {
                String ext = name.substring(dot);
                name = name.substring(0, 200 - ext.length()) + ext;
            } else {
                name = name.substring(0, 200);
            }
        }
        return name;
    }

    public String extractSafeExtension(String sanitizedName) {
        int dot = sanitizedName.lastIndexOf('.');
        if (dot <= 0 || dot == sanitizedName.length() - 1) {
            return "";
        }
        String ext = sanitizedName.substring(dot).toLowerCase();
        if (ext.matches("^\\.[a-z0-9]{1,10}$")) {
            return ext;
        }
        return "";
    }

    private void validateUuid(String value) {
        try {
            UUID.fromString(value);
        } catch (Exception e) {
            throw new SecurityException("Invalid UUID identifier");
        }
    }
}
