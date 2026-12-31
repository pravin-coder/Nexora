package com.nexora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.config.JwtSecretStartupCheck;
import com.nexora.model.UploadSessionRecord;
import com.nexora.repository.UploadSessionRepository;
import com.nexora.service.UploadCleanupService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class SecurityHardeningTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("hardening-test.db"));
        registry.add("nexora.storage-root", () -> tempDir.resolve("storage").toString());
        registry.add("nexora.temp-dir", () -> tempDir.resolve("tmp").toString());
        registry.add("nexora.jwt.secret", () -> "test-secret-that-is-plenty-long-for-hs256-jwt-signing-tests-123456");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UploadSessionRepository uploadSessionRepository;

    @Autowired
    private UploadCleanupService uploadCleanupService;

    @Test
    void rejectsWeakOrPlaceholderJwtSecrets() {
        assertThrows(IllegalStateException.class, () -> JwtSecretStartupCheck.validateSecret(null));
        assertThrows(IllegalStateException.class, () -> JwtSecretStartupCheck.validateSecret("   "));
        assertThrows(IllegalStateException.class, () -> JwtSecretStartupCheck.validateSecret("too-short-secret"));
        assertThrows(IllegalStateException.class, () ->
                JwtSecretStartupCheck.validateSecret("CHANGE_ME_GENERATE_A_64_BYTE_BASE64_SECRET_FOR_PRODUCTION_USE_ONLY"));
        assertThrows(IllegalStateException.class, () ->
                JwtSecretStartupCheck.validateSecret("dev-only-insecure-secret-change-me-at-least-64-bytes-long-for-hs256!!"));
        assertDoesNotThrow(() ->
                JwtSecretStartupCheck.validateSecret("a-strong-random-secret-key-with-plenty-of-entropy-9876543210"));
    }

    @Test
    void changePasswordAndLogoutAllRevokePriorRefreshTokens() throws Exception {
        MvcResult reg = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"pw@example.com","password":"OldPassword123!","displayName":"PW User"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode regJson = objectMapper.readTree(reg.getResponse().getContentAsString());
        String accessToken = regJson.get("accessToken").asText();
        String oldRefresh = regJson.get("refreshToken").asText();

        // Wrong current password -> 401
        mockMvc.perform(post("/api/v1/auth/change-password")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"WrongPassword!","newPassword":"NewPassword456!"}
                                """))
                .andExpect(status().isUnauthorized());

        // Valid password change -> 200 and new tokens
        MvcResult changeRes = mockMvc.perform(post("/api/v1/auth/change-password")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"OldPassword123!","newPassword":"NewPassword456!"}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode changeJson = objectMapper.readTree(changeRes.getResponse().getContentAsString());
        String newAccess = changeJson.get("accessToken").asText();
        String newRefresh = changeJson.get("refreshToken").asText();

        // Old refresh token is revoked
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(oldRefresh)))
                .andExpect(status().isUnauthorized());

        // Log out all devices revokes new refresh token too
        mockMvc.perform(post("/api/v1/auth/logout-all")
                        .header("Authorization", "Bearer " + newAccess))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(newRefresh)))
                .andExpect(status().isUnauthorized());

        // New password works for login
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"pw@example.com","password":"NewPassword456!"}
                                """))
                .andExpect(status().isOk());
    }

    @Test
    void cleanupJobExpiresOldSessionsAndRemovesOrphanedChunkDirs() throws Exception {
        MvcResult reg = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"cleanup@example.com","password":"StrongPassword123!","displayName":"Cleanup"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String userId = objectMapper.readTree(reg.getResponse().getContentAsString()).get("user").get("id").asText();

        Instant now = Instant.now();
        String expiredId = UUID.randomUUID().toString();
        String activeId = UUID.randomUUID().toString();
        String orphanId = UUID.randomUUID().toString();

        uploadSessionRepository.insert(new UploadSessionRecord(
                expiredId, userId, null, "old.bin", "application/octet-stream",
                100L, 1, "", "ACTIVE", now.minus(2, ChronoUnit.DAYS), now.minus(1, ChronoUnit.HOURS)
        ));
        uploadSessionRepository.insert(new UploadSessionRecord(
                activeId, userId, null, "live.bin", "application/octet-stream",
                100L, 1, "", "ACTIVE", now, now.plus(24, ChronoUnit.HOURS)
        ));

        Path expiredDir = tempDir.resolve("tmp/chunks/" + expiredId);
        Path activeDir = tempDir.resolve("tmp/chunks/" + activeId);
        Path orphanDir = tempDir.resolve("tmp/chunks/" + orphanId);
        Files.createDirectories(expiredDir);
        Files.createDirectories(activeDir);
        Files.createDirectories(orphanDir);
        Files.writeString(expiredDir.resolve("chunk_0.part"), "expired");
        Files.writeString(activeDir.resolve("chunk_0.part"), "active");
        Files.writeString(orphanDir.resolve("chunk_0.part"), "orphan");

        UploadCleanupService.CleanupReport report = uploadCleanupService.cleanupExpiredAndOrphanedChunks();
        assertEquals(1, report.expiredSessionsMarked());
        assertEquals(2, report.orphanedChunkDirsRemoved());

        assertEquals("EXPIRED", uploadSessionRepository.findByIdAndOwner(expiredId, userId).orElseThrow().status());
        assertEquals("ACTIVE", uploadSessionRepository.findByIdAndOwner(activeId, userId).orElseThrow().status());
        assertFalse(Files.exists(expiredDir));
        assertFalse(Files.exists(orphanDir));
        assertTrue(Files.exists(activeDir));
    }

    @Test
    void logoutAllRevokesRefreshTokensAcrossMultipleDevices() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"multidev@example.com","password":"StrongPassword123!","displayName":"Multi"}
                                """))
                .andExpect(status().isCreated());

        MvcResult deviceA = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"multidev@example.com","password":"StrongPassword123!"}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode jsonA = objectMapper.readTree(deviceA.getResponse().getContentAsString());
        String accessA = jsonA.get("accessToken").asText();
        String refreshA = jsonA.get("refreshToken").asText();

        MvcResult deviceB = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"multidev@example.com","password":"StrongPassword123!"}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        String refreshB = objectMapper.readTree(deviceB.getResponse().getContentAsString()).get("refreshToken").asText();

        // Device A calls logout-all -> both Device A and Device B refresh tokens are revoked.
        mockMvc.perform(post("/api/v1/auth/logout-all")
                        .header("Authorization", "Bearer " + accessA))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(refreshA)))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(refreshB)))
                .andExpect(status().isUnauthorized());
    }
}
