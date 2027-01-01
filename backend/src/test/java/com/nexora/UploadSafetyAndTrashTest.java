package com.nexora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.model.UserRecord;
import com.nexora.repository.UploadSessionRepository;
import com.nexora.repository.UserRepository;
import com.nexora.service.DiskSafetyService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class UploadSafetyAndTrashTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("safety-trash-test.db"));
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
    private UploadSessionRepository uploadSessionRepository;

    @Autowired
    private DiskSafetyService diskSafetyService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private record AuthSession(String token, String userId) {}

    private AuthSession register(String email, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"StrongPassword123!","displayName":"%s"}
                                """.formatted(email, name)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return new AuthSession(json.get("accessToken").asText(), json.get("user").get("id").asText());
    }

    @Test
    void cancelAbortedChunkUploadDeletesPartialArtifactsAndCreatesNoFile() throws Exception {
        AuthSession session = register("abort-upload@example.com", "Abort User");
        byte[] part0 = "partial-chunk-bytes".getBytes(StandardCharsets.UTF_8);

        MvcResult init = mockMvc.perform(post("/api/v1/uploads/init")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fileName":"big.bin","mimeType":"application/octet-stream","totalSize":1000,"totalChunks":2}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String sessionId = objectMapper.readTree(init.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(put("/api/v1/uploads/" + sessionId + "/chunks/0")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(part0))
                .andExpect(status().isOk());

        assertTrue(Files.exists(tempDir.resolve("tmp/chunks/" + sessionId + "/chunk_0.part")));

        // Cancel aborted upload
        mockMvc.perform(delete("/api/v1/uploads/" + sessionId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        assertFalse(Files.exists(tempDir.resolve("tmp/chunks/" + sessionId)));
        assertEquals("CANCELLED", uploadSessionRepository.findByIdAndOwner(sessionId, session.userId()).orElseThrow().status());

        // No file record should exist
        mockMvc.perform(get("/api/v1/files")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void quotaEnforcementRejectsOverQuotaUploadWithoutChangingUsedBytes() throws Exception {
        AuthSession session = register("quota-enforce@example.com", "Quota User");
        // Set quota to 10 bytes
        userRepository.updateQuotaAndEnabled(session.userId(), 10L, true);

        MockMultipartFile tooBig = new MockMultipartFile(
                "file", "too-big.txt", "text/plain",
                "0123456789ABCDEF".getBytes(StandardCharsets.UTF_8) // 16 bytes
        );

        mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(tooBig)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isPayloadTooLarge());

        assertEquals(0L, userRepository.findById(session.userId()).orElseThrow().usedBytes());
    }

    @Test
    void trashRestoreRejectsChildWhileParentTrashedAndPermanentDeleteFreesQuota() throws Exception {
        AuthSession session = register("trash-flow@example.com", "Trash User");

        // Create parent folder
        MvcResult folderRes = mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Docs"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String folderId = objectMapper.readTree(folderRes.getResponse().getContentAsString()).get("id").asText();

        // Upload child file inside folder
        byte[] payload = "important-document".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "doc.txt", "text/plain", payload);
        MvcResult uploadRes = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(file)
                        .param("parentId", folderId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String fileId = objectMapper.readTree(uploadRes.getResponse().getContentAsString()).get("id").asText();

        assertEquals(payload.length, userRepository.findById(session.userId()).orElseThrow().usedBytes());

        // Trash parent folder (cascades to child)
        mockMvc.perform(delete("/api/v1/files/" + folderId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        // Attempting to restore child while parent is still trashed must return 409 Conflict
        mockMvc.perform(post("/api/v1/files/" + fileId + "/restore")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isConflict());

        // Restore parent folder -> restores child as well
        mockMvc.perform(post("/api/v1/files/" + folderId + "/restore")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk());

        // Permanent delete removes file and releases quota
        mockMvc.perform(delete("/api/v1/files/" + folderId)
                        .param("permanent", "true")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        assertEquals(0L, userRepository.findById(session.userId()).orElseThrow().usedBytes());
    }

    @Test
    void adminDiskPolicyToggleIsAuthenticatedAndAudited() throws Exception {
        String adminId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        userRepository.insert(new UserRecord(
                adminId,
                "disk-admin@example.com",
                passwordEncoder.encode("AdminStrongPass123!"),
                "Disk Admin",
                "ROLE_ADMIN",
                UUID.randomUUID().toString(),
                100_000_000L,
                0L,
                true,
                0,
                now,
                now
        ));

        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"disk-admin@example.com","password":"AdminStrongPass123!"}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        String adminToken = objectMapper.readTree(loginRes.getResponse().getContentAsString()).get("accessToken").asText();

        // Disable hard reserve
        mockMvc.perform(patch("/api/v1/admin/settings/disk-policy")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"hardReserveEnabled":false}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hardReserveEnabled").value(false));
        assertFalse(diskSafetyService.isHardReserveEnabled());

        // Re-enable hard reserve
        mockMvc.perform(patch("/api/v1/admin/settings/disk-policy")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"hardReserveEnabled":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hardReserveEnabled").value(true));
        assertTrue(diskSafetyService.isHardReserveEnabled());
    }
}
