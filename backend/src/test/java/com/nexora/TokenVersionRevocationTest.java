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
}
