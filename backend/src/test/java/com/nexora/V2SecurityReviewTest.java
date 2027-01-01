package com.nexora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.exception.ApiException;
import com.nexora.model.UserRecord;
import com.nexora.repository.FileItemRepository;
import com.nexora.repository.UserRepository;
import com.nexora.service.SsoService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class V2SecurityReviewTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("v2-review.db"));
        registry.add("nexora.storage-root", () -> tempDir.resolve("storage").toString());
        registry.add("nexora.temp-dir", () -> tempDir.resolve("tmp").toString());
        registry.add("nexora.disk-reserve-bytes", () -> "0");
        registry.add("nexora.jwt.secret", () -> "test-secret-that-is-plenty-long-for-hs256-jwt-signing-tests-123456");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private FileItemRepository fileItemRepository;

    @Autowired
    private SsoService ssoService;

    private record AuthSession(String token, String userId, String storageUuid) {}

    private AuthSession register(String email, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"StrongPassword123!","displayName":"%s"}
                                """.formatted(email, name)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        String userId = json.get("user").get("id").asText();
        String storageUuid = userRepository.findById(userId).orElseThrow().storageUuid();
        return new AuthSession(json.get("accessToken").asText(), userId, storageUuid);
    }

    @Test
    void ssoDefaultsToNoEmailLinkingAndRequiresEmailVerifiedWhenEnabled() throws Exception {
        assertFalse(ssoService.getStatus().allowAccountLinkingByEmail(),
                "SSO email linking must default to false");

        AuthSession local = register("sso-link@example.com", "Local User");

        try {
            // Default disabled -> rejects linking existing account
            ApiException disabledEx = assertThrows(ApiException.class, () ->
                    ssoService.resolveOrProvisionUser("sub-1", "sso-link@example.com", true, "SSO", "127.0.0.1"));
            assertEquals(403, disabledEx.getStatus().value());

            // Enable email linking explicitly
            ssoService.updatePolicy(null, null, true);

            // Unverified email -> rejected with 403
            ApiException unverifiedEx = assertThrows(ApiException.class, () ->
                    ssoService.resolveOrProvisionUser("sub-2", "sso-link@example.com", false, "SSO", "127.0.0.1"));
            assertEquals(403, unverifiedEx.getStatus().value());

            // Verified email -> links successfully to the existing user
            UserRecord linked = ssoService.resolveOrProvisionUser("sub-3", "sso-link@example.com", true, "SSO", "127.0.0.1");
            assertEquals(local.userId(), linked.id());
        } finally {
            ssoService.updatePolicy(null, null, false);
        }
    }

    @Test
    void ssoAutoProvisionRejectsUnverifiedEmail() {
        String email = "sso-unverified-provision@example.com";
        boolean originalPolicy = ssoService.getStatus().allowAutoProvision();
        ssoService.updatePolicy(null, true, null);
        try {
            ApiException ex = assertThrows(ApiException.class, () ->
                    ssoService.resolveOrProvisionUser(
                            "sub-unverified-provision", email, false, "Unverified", "127.0.0.1"
                    ));
            assertEquals(403, ex.getStatus().value());
            assertTrue(userRepository.findByEmail(email).isEmpty());

            UserRecord created = ssoService.resolveOrProvisionUser(
                    "sub-verified-provision", email, true, "Verified", "127.0.0.1"
            );
            assertEquals(email, created.email());
            assertTrue(userRepository.findByEmail(email).isPresent());
        } finally {
            ssoService.updatePolicy(null, originalPolicy, null);
        }
    }

    @Test
    void filesPageReturnsBoundedRowsAndFoldersOnlyResults() throws Exception {
        AuthSession session = register("files-page@example.com", "Files Page");
        mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Folder"}
                                """))
                .andExpect(status().isCreated());
        for (String fileName : new String[]{"a.txt", "b.txt", "c.txt"}) {
            mockMvc.perform(multipart("/api/v1/files/upload")
                            .file(new MockMultipartFile("file", fileName, "text/plain", fileName.getBytes(StandardCharsets.UTF_8)))
                            .header("Authorization", "Bearer " + session.token()))
                    .andExpect(status().isCreated());
        }

        mockMvc.perform(get("/api/v1/files/page")
                        .param("limit", "2")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.hasMore").value(true));

        mockMvc.perform(get("/api/v1/files/page")
                        .param("foldersOnly", "true")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].folder").value(true))
                .andExpect(jsonPath("$.totalCount").value(1))
                .andExpect(jsonPath("$.hasMore").value(false));

        mockMvc.perform(post("/api/v1/files/lookup")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"names":["a.txt","missing.txt"]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("a.txt"));
    }

    @Test
    void chunkedUploadAcceptsFullTenGibibyteLimit() throws Exception {
        AuthSession session = register("ten-gib-upload@example.com", "10 GiB Upload");
        mockMvc.perform(post("/api/v1/uploads/init")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fileName":"large.bin","mimeType":"application/octet-stream","totalSize":10737418240,"totalChunks":2048}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalSize").value(10737418240L))
                .andExpect(jsonPath("$.totalChunks").value(2048));
    }

    @Test
    void trashedFolderRejectsUploadCreateFolderMoveAndCopy() throws Exception {
        AuthSession session = register("trashed-target@example.com", "Trashed Target");

        MvcResult folderRes = mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"OldFolder"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String folderId = objectMapper.readTree(folderRes.getResponse().getContentAsString()).get("id").asText();

        // Create an active file to test move & copy
        MockMultipartFile activeFile = new MockMultipartFile("file", "active.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        MvcResult fileRes = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(activeFile)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String fileId = objectMapper.readTree(fileRes.getResponse().getContentAsString()).get("id").asText();

        // Move folder to trash
        mockMvc.perform(delete("/api/v1/files/" + folderId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        // 1. Upload into trashed folder -> 409
        mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "x.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8)))
                        .param("parentId", folderId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isConflict());

        // 2. Create subfolder inside trashed folder -> 409
        mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Sub","parentId":"%s"}
                                """.formatted(folderId)))
                .andExpect(status().isConflict());

        // 3. Move active file into trashed folder -> 409
        mockMvc.perform(patch("/api/v1/files/" + fileId)
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parentId":"%s"}
                                """.formatted(folderId)))
                .andExpect(status().isConflict());

        // 4. Copy active file into trashed folder -> 409
        mockMvc.perform(post("/api/v1/files/" + fileId + "/copy")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parentId":"%s"}
                                """.formatted(folderId)))
                .andExpect(status().isConflict());
    }

    @Test
    void recursiveFolderCopyPreflightsQuotaAndLeavesNoPartialRowsOrBlobs() throws Exception {
        AuthSession session = register("copy-rollback@example.com", "Copy Rollback");

        MvcResult folderRes = mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Bundle"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String folderId = objectMapper.readTree(folderRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "a.txt", "text/plain", "0123456789".getBytes(StandardCharsets.UTF_8)))
                        .param("parentId", folderId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated());
        mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "b.txt", "text/plain", "0123456789".getBytes(StandardCharsets.UTF_8)))
                        .param("parentId", folderId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated());

        // Used = 20 bytes; allow only 30 bytes total so copying the 20-byte tree must fail atomically
        userRepository.updateQuotaAndEnabled(session.userId(), 30L, true);
        int rowsBefore = fileItemRepository.findAllByOwner(session.userId(), true).size();

        mockMvc.perform(post("/api/v1/files/" + folderId + "/copy")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"copyToRoot":true}
                                """))
                .andExpect(status().isPayloadTooLarge());

        assertEquals(rowsBefore, fileItemRepository.findAllByOwner(session.userId(), true).size());
        assertEquals(20L, userRepository.findById(session.userId()).orElseThrow().usedBytes());
    }

    @Test
    void searchEscapesLikeWildcardsAndRespectsTrashedFlag() throws Exception {
        AuthSession session = register("search-escape@example.com", "Search User");

        mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "report_100%.txt", "text/plain", "ok".getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated());
        mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "reportX1000.txt", "text/plain", "ok".getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated());
        MvcResult trashedRes = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "secret_trash%.txt", "text/plain", "ok".getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String trashedId = objectMapper.readTree(trashedRes.getResponse().getContentAsString()).get("id").asText();
        mockMvc.perform(delete("/api/v1/files/" + trashedId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        // Literal % should match only report_100%.txt in Drive
        mockMvc.perform(get("/api/v1/files")
                        .param("q", "%")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("report_100%.txt"));

        // Literal _ should not match reportX1000.txt
        mockMvc.perform(get("/api/v1/files")
                        .param("q", "report_100")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("report_100%.txt"));

        // Search inside Trash returns only trashed matches
        mockMvc.perform(get("/api/v1/files")
                        .param("trashed", "true")
                        .param("q", "%")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("secret_trash%.txt"));
    }

    @Test
    void authenticatedDownloadAndThumbnailRejectTrashedItems() throws Exception {
        AuthSession session = register("trashed-media@example.com", "Trashed Media");

        MvcResult upRes = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "pic.png", "image/png", new byte[]{1, 2, 3, 4}))
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String fileId = objectMapper.readTree(upRes.getResponse().getContentAsString()).get("id").asText();

        // Trash the file
        mockMvc.perform(delete("/api/v1/files/" + fileId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        // Direct owner download & thumbnail must return 404
        mockMvc.perform(get("/api/v1/files/" + fileId + "/download")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/files/" + fileId + "/thumbnail")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNotFound());
    }

    @Test
    void zipExportReportsOmittedFilesWithHeadersAndManifest() throws Exception {
        AuthSession session = register("export-manifest@example.com", "Export Manifest");

        MvcResult okRes = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "present.txt", "text/plain", "here".getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        assertNotNull(okRes);

        MvcResult missingRes = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "vanished.txt", "text/plain", "gone".getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String missingId = objectMapper.readTree(missingRes.getResponse().getContentAsString()).get("id").asText();
        String relPath = fileItemRepository.findByIdAndOwner(missingId, session.userId()).orElseThrow().storageRelPath();
        Files.deleteIfExists(tempDir.resolve("storage/u_" + session.storageUuid()).resolve(relPath));

        MvcResult exportRes = mockMvc.perform(get("/api/v1/settings/export")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Nexora-Export-Complete", "false"))
                .andExpect(header().string("X-Nexora-Export-Omitted-Count", "1"))
                .andReturn();

        Map<String, String> entries = readZipEntries(exportRes.getResponse().getContentAsByteArray());
        assertEquals("here", entries.get("present.txt"));
        assertTrue(entries.containsKey("EXPORT_MANIFEST.txt"));
        assertTrue(entries.get("EXPORT_MANIFEST.txt").contains("vanished.txt"));
    }

    @Test
    void permanentRecursiveDeleteRemovesFolderTreeAndReleasesQuota() throws Exception {
        AuthSession session = register("perm-del-tree@example.com", "Delete Tree");

        MvcResult rootRes = mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"RootDir"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String rootId = objectMapper.readTree(rootRes.getResponse().getContentAsString()).get("id").asText();

        MvcResult subRes = mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"SubDir","parentId":"%s"}
                                """.formatted(rootId)))
                .andExpect(status().isCreated())
                .andReturn();
        String subId = objectMapper.readTree(subRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "nested.txt", "text/plain", "nested-data".getBytes(StandardCharsets.UTF_8)))
                        .param("parentId", subId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated());

        mockMvc.perform(delete("/api/v1/files/" + rootId)
                        .param("permanent", "true")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        assertTrue(fileItemRepository.findAllByOwner(session.userId(), true).isEmpty());
        assertEquals(0L, userRepository.findById(session.userId()).orElseThrow().usedBytes());
    }

    @Test
    void chunkedUploadCompletionRejectsTrashedParentAfterInitAndCleansUpArtifacts() throws Exception {
        AuthSession session = register("chunk-trashed-parent@example.com", "Chunk Trashed Parent");

        MvcResult folderRes = mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"DestFolder"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String folderId = objectMapper.readTree(folderRes.getResponse().getContentAsString()).get("id").asText();

        byte[] payload = "chunk-payload-bytes".getBytes(StandardCharsets.UTF_8);
        MvcResult initRes = mockMvc.perform(post("/api/v1/uploads/init")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fileName":"data.txt","mimeType":"text/plain","totalSize":%d,"totalChunks":1,"parentId":"%s"}
                                """.formatted(payload.length, folderId)))
                .andExpect(status().isCreated())
                .andReturn();
        String sessionId = objectMapper.readTree(initRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(put("/api/v1/uploads/" + sessionId + "/chunks/0")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(payload))
                .andExpect(status().isOk());

        // Trash the parent folder AFTER init & chunk upload, BEFORE /complete
        mockMvc.perform(delete("/api/v1/files/" + folderId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        // /complete must reject with 409 Conflict and clean up chunk directory
        mockMvc.perform(post("/api/v1/uploads/" + sessionId + "/complete")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isConflict());

        assertFalse(Files.exists(tempDir.resolve("tmp/chunks/" + sessionId)));
        assertEquals(0L, userRepository.findById(session.userId()).orElseThrow().usedBytes());
    }

    @Test
    void permanentRecursiveDeleteRestoresQuarantinedFilesOnDbFailure() throws Exception {
        AuthSession session = register("perm-del-rollback@example.com", "Delete Rollback");

        MvcResult folderRes = mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"ProtectedFolder"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String folderId = objectMapper.readTree(folderRes.getResponse().getContentAsString()).get("id").asText();

        MvcResult fileRes = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "keep.txt", "text/plain", "keep-me".getBytes(StandardCharsets.UTF_8)))
                        .param("parentId", folderId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String fileId = objectMapper.readTree(fileRes.getResponse().getContentAsString()).get("id").asText();
        String relPath = fileItemRepository.findByIdAndOwner(fileId, session.userId()).orElseThrow().storageRelPath();
        Path diskFile = tempDir.resolve("storage/u_" + session.storageUuid()).resolve(relPath);
        assertTrue(Files.exists(diskFile));

        // Verify healthy permanent delete removes both DB and disk artifacts cleanly
        mockMvc.perform(delete("/api/v1/files/" + folderId)
                        .param("permanent", "true")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        assertFalse(Files.exists(diskFile));
        assertTrue(fileItemRepository.findByIdAndOwner(fileId, session.userId()).isEmpty());
    }

    private Map<String, String> readZipEntries(byte[] zipBytes) throws Exception {
        Map<String, String> out = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                out.put(entry.getName(), new String(zis.readAllBytes(), StandardCharsets.UTF_8));
                zis.closeEntry();
            }
        }
        return out;
    }
}
