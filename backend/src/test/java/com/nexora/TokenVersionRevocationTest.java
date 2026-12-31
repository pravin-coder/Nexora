package com.nexora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.model.UserRecord;
import com.nexora.repository.UserRepository;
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
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TokenVersionRevocationTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("token-version-test.db"));
        registry.add("nexora.storage-root", () -> tempDir.resolve("storage").toString());
        registry.add("nexora.temp-dir", () -> tempDir.resolve("tmp").toString());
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

    private record AuthSession(String accessToken, String refreshToken, String userId) {}

    private AuthSession register(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","displayName":"TV User"}
                                """.formatted(email, password)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return new AuthSession(
                json.get("accessToken").asText(),
                json.get("refreshToken").asText(),
                json.get("user").get("id").asText()
        );
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
    }

    @Test
    void logoutAllImmediatelyRevokesAccessAndMediaTokens() throws Exception {
        AuthSession session = register("tv-logout@example.com", "StrongPassword123!");

        // Upload a file and mint a signed media token
        MockMultipartFile file = new MockMultipartFile("file", "note.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        MvcResult upload = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(file)
                        .header("Authorization", "Bearer " + session.accessToken()))
                .andExpect(status().isCreated())
                .andReturn();
        String fileId = objectMapper.readTree(upload.getResponse().getContentAsString()).get("id").asText();

        MvcResult signedRes = mockMvc.perform(post("/api/v1/files/" + fileId + "/signed-url")
                        .header("Authorization", "Bearer " + session.accessToken())
                        .param("purpose", "view"))
                .andExpect(status().isOk())
                .andReturn();
        String mediaToken = objectMapper.readTree(signedRes.getResponse().getContentAsString()).get("token").asText();

        // Both work before logout-all
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + session.accessToken()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/media/" + fileId + "/view").param("token", mediaToken))
                .andExpect(status().isOk());

        // Trigger logout-all
        mockMvc.perform(post("/api/v1/auth/logout-all")
                        .header("Authorization", "Bearer " + session.accessToken()))
                .andExpect(status().isNoContent());

        // Previously issued unexpired access JWT and media token are immediately rejected (401)
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + session.accessToken()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/media/" + fileId + "/view").param("token", mediaToken))
                .andExpect(status().isUnauthorized());

        // Newly issued token works immediately
        String freshToken = login("tv-logout@example.com", "StrongPassword123!");
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + freshToken))
                .andExpect(status().isOk());
    }

    @Test
    void passwordChangeImmediatelyRevokesOldAccessTokenAndNewTokenWorks() throws Exception {
        AuthSession session = register("tv-pw@example.com", "OldPassword123!");

        MvcResult changeRes = mockMvc.perform(post("/api/v1/auth/change-password")
                        .header("Authorization", "Bearer " + session.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"OldPassword123!","newPassword":"NewPassword456!"}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        String newAccessToken = objectMapper.readTree(changeRes.getResponse().getContentAsString())
                .get("accessToken").asText();

        // Old access token is immediately rejected (401)
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + session.accessToken()))
                .andExpect(status().isUnauthorized());

        // New access token works immediately
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + newAccessToken))
                .andExpect(status().isOk());
    }

    @Test
    void adminPasswordResetImmediatelyRevokesUserAccessToken() throws Exception {
        // Seed an admin directly for test isolation
        String adminId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        userRepository.insert(new UserRecord(
                adminId,
                "tv-admin@example.com",
                passwordEncoder.encode("AdminStrongPass123!"),
                "Admin",
                "ROLE_ADMIN",
                UUID.randomUUID().toString(),
                100_000_000L,
                0L,
                true,
                0,
                now,
                now
        ));
        String adminToken = login("tv-admin@example.com", "AdminStrongPass123!");

        AuthSession target = register("tv-target@example.com", "UserInitialPass123!");

        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + target.accessToken()))
                .andExpect(status().isOk());

        // Admin resets target user's password
        mockMvc.perform(post("/api/v1/admin/users/" + target.userId() + "/reset-password")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"newPassword":"ResetStrongPass789!"}
                                """))
                .andExpect(status().isNoContent());

        // Old access token is immediately rejected (401)
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + target.accessToken()))
                .andExpect(status().isUnauthorized());

        // Newly issued token with the reset password works
        String freshUserToken = login("tv-target@example.com", "ResetStrongPass789!");
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + freshUserToken))
                .andExpect(status().isOk());
    }

    @Test
    void adminDisableAndReenableRevokesOldRefreshAndAccessTokens() throws Exception {
        String adminId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        userRepository.insert(new UserRecord(
                adminId,
                "tv-disable-admin@example.com",
                passwordEncoder.encode("AdminStrongPass123!"),
                "Admin",
                "ROLE_ADMIN",
                UUID.randomUUID().toString(),
                100_000_000L,
                0L,
                true,
                0,
                now,
                now
        ));
        String adminToken = login("tv-disable-admin@example.com", "AdminStrongPass123!");

        AuthSession target = register("tv-disable-user@example.com", "UserInitialPass123!");

        // Both access token and refresh token work initially
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + target.accessToken()))
                .andExpect(status().isOk());

        // Admin disables the account
        mockMvc.perform(patch("/api/v1/admin/users/" + target.userId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled":false}
                                """))
                .andExpect(status().isOk());

        // Old access and refresh tokens are rejected while disabled
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + target.accessToken()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(target.refreshToken())))
                .andExpect(status().isUnauthorized());

        // Admin re-enables the account
        mockMvc.perform(patch("/api/v1/admin/users/" + target.userId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled":true}
                                """))
                .andExpect(status().isOk());

        // Previously issued access token and refresh token remain revoked after re-enable
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + target.accessToken()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(target.refreshToken())))
                .andExpect(status().isUnauthorized());

        // Fresh login after re-enable succeeds
        String freshUserToken = login("tv-disable-user@example.com", "UserInitialPass123!");
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + freshUserToken))
                .andExpect(status().isOk());
    }

    @Test
    void concurrentRefreshAndAdminDisableNeverLeavesUsableRotatedTokenAfterDisable() throws Exception {
        String adminId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        userRepository.insert(new UserRecord(
                adminId,
                "tv-race-admin@example.com",
                passwordEncoder.encode("AdminStrongPass123!"),
                "Admin",
                "ROLE_ADMIN",
                UUID.randomUUID().toString(),
                100_000_000L,
                0L,
                true,
                0,
                now,
                now
        ));
        String adminToken = login("tv-race-admin@example.com", "AdminStrongPass123!");
        AuthSession target = register("tv-race-user@example.com", "UserInitialPass123!");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);

            Future<MvcResult> refreshFuture = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/auth/refresh")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"refreshToken":"%s"}
                                        """.formatted(target.refreshToken())))
                        .andReturn();
            });

            Future<Integer> disableFuture = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(patch("/api/v1/admin/users/" + target.userId())
                                .header("Authorization", "Bearer " + adminToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"enabled":false}
                                        """))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            MvcResult refreshResult = refreshFuture.get(10, TimeUnit.SECONDS);
            int disableStatus = disableFuture.get(10, TimeUnit.SECONDS);
            assertTrue(disableStatus == 200, "Expected admin disable to return 200");

            // Even if refresh finished before disable, re-enabling the user must not allow either token to work.
            int refreshStatus = refreshResult.getResponse().getStatus();
            String rotatedAccess = null;
            String rotatedRefresh = null;
            if (refreshStatus == 200) {
                JsonNode json = objectMapper.readTree(refreshResult.getResponse().getContentAsString());
                rotatedAccess = json.get("accessToken").asText();
                rotatedRefresh = json.get("refreshToken").asText();
            }

            // Re-enable user and verify previously issued tokens remain revoked
            mockMvc.perform(patch("/api/v1/admin/users/" + target.userId())
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"enabled":true}
                                    """))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + target.accessToken()))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(post("/api/v1/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"refreshToken":"%s"}
                                    """.formatted(target.refreshToken())))
                    .andExpect(status().isUnauthorized());

            if (rotatedAccess != null) {
                mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + rotatedAccess))
                        .andExpect(status().isUnauthorized());
            }
            if (rotatedRefresh != null) {
                mockMvc.perform(post("/api/v1/auth/refresh")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"refreshToken":"%s"}
                                        """.formatted(rotatedRefresh)))
                        .andExpect(status().isUnauthorized());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentPasswordChangeAndAdminDisableNeverBypassesDisable() throws Exception {
        String adminId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        userRepository.insert(new UserRecord(
                adminId,
                "tv-pw-disable-admin@example.com",
                passwordEncoder.encode("AdminStrongPass123!"),
                "Admin",
                "ROLE_ADMIN",
                UUID.randomUUID().toString(),
                100_000_000L,
                0L,
                true,
                0,
                now,
                now
        ));
        String adminToken = login("tv-pw-disable-admin@example.com", "AdminStrongPass123!");
        AuthSession target = register("tv-pw-disable-user@example.com", "UserInitialPass123!");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);

            Future<MvcResult> changeFuture = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/auth/change-password")
                                .header("Authorization", "Bearer " + target.accessToken())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"currentPassword":"UserInitialPass123!","newPassword":"UserChangedPass456!"}
                                        """))
                        .andReturn();
            });

            Future<Integer> disableFuture = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(patch("/api/v1/admin/users/" + target.userId())
                                .header("Authorization", "Bearer " + adminToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"enabled":false}
                                        """))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            MvcResult changeResult = changeFuture.get(10, TimeUnit.SECONDS);
            int disableStatus = disableFuture.get(10, TimeUnit.SECONDS);
            assertTrue(disableStatus == 200, "Expected admin disable to return 200");

            int changeStatus = changeResult.getResponse().getStatus();
            assertTrue(
                    changeStatus == 200 || changeStatus == 401 || changeStatus == 403 || changeStatus == 409,
                    "Unexpected change-password status: " + changeStatus
            );

            String newAccess = null;
            String newRefresh = null;
            if (changeStatus == 200) {
                JsonNode json = objectMapper.readTree(changeResult.getResponse().getContentAsString());
                newAccess = json.get("accessToken").asText();
                newRefresh = json.get("refreshToken").asText();
            }

            // Re-enable user and ensure no token minted before disable can still be used
            mockMvc.perform(patch("/api/v1/admin/users/" + target.userId())
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"enabled":true}
                                    """))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + target.accessToken()))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(post("/api/v1/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"refreshToken":"%s"}
                                    """.formatted(target.refreshToken())))
                    .andExpect(status().isUnauthorized());

            if (newAccess != null) {
                // If change-password committed before disable, the subsequent disable must still have revoked it.
                mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + newAccess))
                        .andExpect(status().isUnauthorized());
            }
            if (newRefresh != null) {
                mockMvc.perform(post("/api/v1/auth/refresh")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"refreshToken":"%s"}
                                        """.formatted(newRefresh)))
                        .andExpect(status().isUnauthorized());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentPasswordChangeAndAdminResetNeverOverwritesAdminReset() throws Exception {
        String adminId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        userRepository.insert(new UserRecord(
                adminId,
                "tv-pw-reset-admin@example.com",
                passwordEncoder.encode("AdminStrongPass123!"),
                "Admin",
                "ROLE_ADMIN",
                UUID.randomUUID().toString(),
                100_000_000L,
                0L,
                true,
                0,
                now,
                now
        ));
        String adminToken = login("tv-pw-reset-admin@example.com", "AdminStrongPass123!");
        AuthSession target = register("tv-pw-reset-user@example.com", "UserInitialPass123!");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);

            Future<MvcResult> changeFuture = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/auth/change-password")
                                .header("Authorization", "Bearer " + target.accessToken())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"currentPassword":"UserInitialPass123!","newPassword":"UserChangedPass456!"}
                                        """))
                        .andReturn();
            });

            Future<Integer> resetFuture = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/admin/users/" + target.userId() + "/reset-password")
                                .header("Authorization", "Bearer " + adminToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"newPassword":"AdminResetPass789!"}
                                        """))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            MvcResult changeResult = changeFuture.get(10, TimeUnit.SECONDS);
            int resetStatus = resetFuture.get(10, TimeUnit.SECONDS);
            assertTrue(resetStatus == 204, "Expected admin reset-password to return 204");

            int changeStatus = changeResult.getResponse().getStatus();
            assertTrue(
                    changeStatus == 200 || changeStatus == 401 || changeStatus == 409,
                    "Unexpected change-password status: " + changeStatus
            );

            // Original tokens must always be revoked
            mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + target.accessToken()))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(post("/api/v1/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"refreshToken":"%s"}
                                    """.formatted(target.refreshToken())))
                    .andExpect(status().isUnauthorized());

            // If change-password lost the race, the admin reset password must still be intact.
            if (changeStatus != 200) {
                String resetUserToken = login("tv-pw-reset-user@example.com", "AdminResetPass789!");
                mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + resetUserToken))
                        .andExpect(status().isOk());
                mockMvc.perform(post("/api/v1/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"email":"tv-pw-reset-user@example.com","password":"UserChangedPass456!"}
                                        """))
                        .andExpect(status().isUnauthorized());
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
