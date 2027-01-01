package com.nexora;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.model.UserRecord;
import com.nexora.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ExternalBackupSyncTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("backup-sync-test.db"));
        registry.add("nexora.storage-root", () -> tempDir.resolve("storage").toString());
        registry.add("nexora.temp-dir", () -> tempDir.resolve("tmp").toString());
        registry.add("nexora.backup-sync-dir", () -> tempDir.resolve("backup-sync").toString());
        registry.add("nexora.jwt.secret", () -> "test-secret-that-is-plenty-long-for-hs256-jwt-signing-tests-123456");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private String loginAdmin(String email) throws Exception {
        Instant now = Instant.now();
        userRepository.insert(new UserRecord(
                UUID.randomUUID().toString(),
                email,
                passwordEncoder.encode("AdminStrongPass123!"),
                "Backup Admin",
                "ROLE_ADMIN",
                UUID.randomUUID().toString(),
                100_000_000L,
                0L,
                true,
                0,
                now,
                now
        ));
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"AdminStrongPass123!"}
                                """.formatted(email)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
    }

    @Test
    void nonAdminCannotAccessBackupSyncEndpoints() throws Exception {
        MvcResult reg = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"nonadmin-sync@example.com","password":"StrongPassword123!","displayName":"Regular"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String userToken = objectMapper.readTree(reg.getResponse().getContentAsString()).get("accessToken").asText();

        mockMvc.perform(get("/api/v1/admin/backup-sync/status")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectsSystemPathsAndQueuesDryRunRequestSafely() throws Exception {
        String adminToken = loginAdmin("backup-admin@example.com");

        // System paths and traversal must be rejected
        mockMvc.perform(patch("/api/v1/admin/backup-sync/config")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled":true,"targetMount":"/etc/cron.d","schedule":"daily"}
                                """))
                .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/v1/admin/backup-sync/config")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled":true,"targetMount":"/media/../root","schedule":"daily"}
                                """))
                .andExpect(status().isBadRequest());

        // Invalid schedule rejected
        mockMvc.perform(patch("/api/v1/admin/backup-sync/config")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled":true,"targetMount":"/media/nexora-backup","schedule":"every-second"}
                                """))
                .andExpect(status().isBadRequest());

        // Valid config persists and trigger creates request.json
        mockMvc.perform(patch("/api/v1/admin/backup-sync/config")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled":true,"targetMount":"/media/nexora-backup","schedule":"daily"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.schedule").value("daily"));

        mockMvc.perform(post("/api/v1/admin/backup-sync/trigger")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"dryRun":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("Syncing"));

        assertTrue(Files.isRegularFile(tempDir.resolve("backup-sync/config.json")));
        assertTrue(Files.isRegularFile(tempDir.resolve("backup-sync/request.json")));
        assertTrue(Files.isRegularFile(tempDir.resolve("backup-sync/status.json")));
    }
}
