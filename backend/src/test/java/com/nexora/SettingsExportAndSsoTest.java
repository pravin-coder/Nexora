package com.nexora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.config.NexoraProperties;
import com.nexora.model.UserRecord;
import com.nexora.repository.UserRepository;
import com.nexora.service.SsoService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class SettingsExportAndSsoTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("settings-export-sso.db"));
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
    private NexoraProperties properties;

    @Autowired
    private SsoService ssoService;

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

    private String seedAndLoginAdmin(String email) throws Exception {
        Instant now = Instant.now();
        userRepository.insert(new UserRecord(
                UUID.randomUUID().toString(),
                email,
                passwordEncoder.encode("AdminStrongPass123!"),
                "Admin User",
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
    void themeAndSettingsPersistAndValidate() throws Exception {
        AuthSession session = register("settings-user@example.com", "Settings User");

        // Defaults
        mockMvc.perform(get("/api/v1/settings")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.theme").value("light"))
                .andExpect(jsonPath("$.uploadConcurrency").value(1))
                .andExpect(jsonPath("$.notificationsEnabled").value(true));

        // Invalid theme rejected
        mockMvc.perform(patch("/api/v1/settings")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"theme":"purple"}
                                """))
                .andExpect(status().isBadRequest());

        // Invalid concurrency rejected
        mockMvc.perform(patch("/api/v1/settings")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"uploadConcurrency":10}
                                """))
                .andExpect(status().isBadRequest());

        // Persist valid preferences
        mockMvc.perform(patch("/api/v1/settings")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"theme":"light","uploadConcurrency":2,"notificationsEnabled":false}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.theme").value("light"))
                .andExpect(jsonPath("$.uploadConcurrency").value(2))
                .andExpect(jsonPath("$.notificationsEnabled").value(false));

        // Read back confirms persistence
        mockMvc.perform(get("/api/v1/settings")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.theme").value("light"))
                .andExpect(jsonPath("$.uploadConcurrency").value(2))
                .andExpect(jsonPath("$.notificationsEnabled").value(false));
    }

    @Test
    void exportAllDataStreamsValidZipPreservingHierarchyAndExcludingTrashedByDefault() throws Exception {
        AuthSession session = register("export-user@example.com", "Export User");

        // Create folder
        MvcResult folderRes = mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Work"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String folderId = objectMapper.readTree(folderRes.getResponse().getContentAsString()).get("id").asText();

        // Upload active file inside folder
        byte[] workBytes = "quarterly-report-contents".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile activeFile = new MockMultipartFile("file", "report.txt", "text/plain", workBytes);
        mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(activeFile)
                        .param("parentId", folderId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated());

        // Upload & trash another file
        MockMultipartFile trashedFile = new MockMultipartFile("file", "old.txt", "text/plain", "old-data".getBytes(StandardCharsets.UTF_8));
        MvcResult trashedUp = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(trashedFile)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String trashedId = objectMapper.readTree(trashedUp.getResponse().getContentAsString()).get("id").asText();
        mockMvc.perform(delete("/api/v1/files/" + trashedId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        // Stream ZIP export (excluding trash)
        MvcResult exportRes = mockMvc.perform(get("/api/v1/settings/export")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/zip"))
                .andReturn();

        byte[] zipBytes = exportRes.getResponse().getContentAsByteArray();
        Map<String, String> entries = readZipEntries(zipBytes);
        assertEquals(1, entries.size());
        assertEquals("quarterly-report-contents", entries.get("Work/report.txt"));

        // Include trash
        MvcResult exportWithTrash = mockMvc.perform(get("/api/v1/settings/export")
                        .param("includeTrashed", "true")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andReturn();
        Map<String, String> entriesWithTrash = readZipEntries(exportWithTrash.getResponse().getContentAsByteArray());
        assertEquals(2, entriesWithTrash.size());
        assertEquals("old-data", entriesWithTrash.get("Trash/old.txt"));
    }

    @Test
    void adminQuotaUpdateAndOverviewBreakdownWorkAndRejectNonAdmin() throws Exception {
        AuthSession regular = register("regular-quota@example.com", "Regular");
        String adminToken = seedAndLoginAdmin("quota-admin@example.com");

        // Regular user cannot update quotas
        mockMvc.perform(patch("/api/v1/admin/users/" + regular.userId())
                        .header("Authorization", "Bearer " + regular.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"quotaBytes":5000}
                                """))
                .andExpect(status().isForbidden());

        // Negative quota rejected for admin
        mockMvc.perform(patch("/api/v1/admin/users/" + regular.userId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"quotaBytes":-100}
                                """))
                .andExpect(status().isBadRequest());

        // Valid quota update
        mockMvc.perform(patch("/api/v1/admin/users/" + regular.userId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"quotaBytes":1048576}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quotaBytes").value(1048576));

        // Overview exposes categories and sso sections
        mockMvc.perform(get("/api/v1/admin/overview")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories.imagesBytes").exists())
                .andExpect(jsonPath("$.sso.enabled").value(false));
    }

    @Test
    void ssoStatusAndCallbackErrorHandlingWorkCleanly() throws Exception {
        // Public status works when disabled
        mockMvc.perform(get("/api/v1/auth/sso/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.configured").value(false));

        // Start returns 503 when disabled/unconfigured
        mockMvc.perform(get("/api/v1/auth/sso/start"))
                .andExpect(status().isServiceUnavailable());

        // Callback with provider error redirects cleanly with sso_error
        mockMvc.perform(get("/api/v1/auth/sso/callback")
                        .param("error", "access_denied")
                        .param("error_description", "User cancelled login"))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, "/?sso_error=User+cancelled+login"));

        // Callback missing code/state redirects cleanly with sso_error
        mockMvc.perform(get("/api/v1/auth/sso/callback"))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, org.hamcrest.Matchers.startsWith("/?sso_error=")));

        mockMvc.perform(get("/login/oauth2/code/google")
                        .param("error", "access_denied")
                        .param("error_description", "User cancelled login"))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, "/?sso_error=User+cancelled+login"));
    }

    @Test
    void googleSsoConfigurationUsesProviderDefaultsAndCallbackCookiePath() throws Exception {
        NexoraProperties.Sso sso = properties.getSso();
        boolean wasEnabled = ssoService.getStatus().enabled();
        boolean oldConfiguredEnabled = sso.isEnabled();
        String oldProvider = sso.getProvider();
        String oldIssuer = sso.getIssuerUri();
        String oldClientId = sso.getClientId();
        String oldClientSecret = sso.getClientSecret();
        String oldRedirectUri = sso.getRedirectUri();

        try {
            sso.setEnabled(true);
            sso.setProvider("google");
            sso.setIssuerUri("https://accounts.google.com");
            sso.setClientId("test-google-client-id");
            sso.setClientSecret("test-google-client-secret");
            sso.setRedirectUri("https://homeserver.tail9f57bb.ts.net/login/oauth2/code/google");
            ssoService.updatePolicy(true, null, null);

            mockMvc.perform(get("/api/v1/auth/sso/status"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.enabled").value(true))
                    .andExpect(jsonPath("$.configured").value(true))
                    .andExpect(jsonPath("$.providerName").value("Google"));

            MvcResult start = mockMvc.perform(get("/api/v1/auth/sso/start"))
                    .andExpect(status().isFound())
                    .andExpect(header().string(HttpHeaders.LOCATION,
                            org.hamcrest.Matchers.startsWith("https://accounts.google.com/o/oauth2/v2/auth?")))
                    .andReturn();
            assertTrue(start.getResponse().getHeader(HttpHeaders.SET_COOKIE)
                    .contains("Path=/login/oauth2/code/google"));
        } finally {
            sso.setEnabled(oldConfiguredEnabled);
            sso.setProvider(oldProvider);
            sso.setIssuerUri(oldIssuer);
            sso.setClientId(oldClientId);
            sso.setClientSecret(oldClientSecret);
            sso.setRedirectUri(oldRedirectUri);
            ssoService.updatePolicy(wasEnabled, null, null);
        }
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
