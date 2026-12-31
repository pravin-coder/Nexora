package com.nexora;

import com.nexora.config.NexoraProperties;
import com.nexora.service.StoragePathService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StoragePathServiceTest {

    @TempDir
    Path tempDir;

    private StoragePathService createService() {
        NexoraProperties props = new NexoraProperties();
        props.setStorageRoot(tempDir.resolve("storage").toString());
        props.setTempDir(tempDir.resolve("tmp").toString());
        StoragePathService service = new StoragePathService(props);
        service.ensureBaseDirectories();
        return service;
    }

    @Test
    void provisionsIsolatedUserFolder() {
        StoragePathService service = createService();
        String storageUuid = UUID.randomUUID().toString();
        Path root = service.provisionUserRoot(storageUuid);
        assertTrue(root.endsWith("u_" + storageUuid));
        assertTrue(Files.isDirectory(root.resolve("files")));
        assertTrue(Files.isDirectory(root.resolve("thumbs")));
    }

    @Test
    void blocksPathTraversalAndAbsolutePaths() {
        StoragePathService service = createService();
        String storageUuid = UUID.randomUUID().toString();
        service.provisionUserRoot(storageUuid);

        assertThrows(SecurityException.class, () -> service.resolveUserFile(storageUuid, "../other/secret.txt"));
        assertThrows(SecurityException.class, () -> service.resolveUserFile(storageUuid, "files/../../etc/passwd"));
        assertThrows(SecurityException.class, () -> service.resolveUserFile(storageUuid, "/etc/passwd"));
        assertThrows(SecurityException.class, () -> service.resolveUserFile(storageUuid, "C:\\Windows\\System32\\cmd.exe"));
        assertThrows(SecurityException.class, () -> service.resolveUserFile(storageUuid, "files/bad\0.png"));
    }

    @Test
    void blocksSymlinkEscapeOutsideUserRoot() throws IOException {
        StoragePathService service = createService();
        String userA = UUID.randomUUID().toString();
        String userB = UUID.randomUUID().toString();
        Path rootA = service.provisionUserRoot(userA);
        Path rootB = service.provisionUserRoot(userB);

        Path secretB = rootB.resolve("files/secret.txt");
        Files.writeString(secretB, "top-secret");

        Path symlink = rootA.resolve("files/escape.txt");
        Files.createSymbolicLink(symlink, secretB);

        assertThrows(SecurityException.class, () -> service.resolveUserFile(userA, "files/escape.txt"));
    }

    @Test
    void sanitizesFilenamesSafely() {
        StoragePathService service = createService();
        assertEquals("passwd", service.sanitizeFileName("../../etc/passwd"));
        assertEquals("photo.jpg", service.sanitizeFileName("C:\\Users\\bob\\photo.jpg"));
        assertThrows(SecurityException.class, () -> service.sanitizeFileName(".."));
        assertThrows(SecurityException.class, () -> service.sanitizeFileName("bad\0name.txt"));
    }

    @Test
    void allowsValidPathInsideUserRoot() {
        StoragePathService service = createService();
        String storageUuid = UUID.randomUUID().toString();
        Path root = service.provisionUserRoot(storageUuid);
        Path resolved = service.resolveUserFile(storageUuid, "files/test.jpg");
        assertTrue(resolved.startsWith(root));
    }
}
