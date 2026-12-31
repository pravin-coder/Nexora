package com.nexora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Path;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class SignedMediaUrlTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("signed-media-test.db"));
        registry.add("nexora.storage-root", () -> tempDir.resolve("storage").toString());
        registry.add("nexora.temp-dir", () -> tempDir.resolve("tmp").toString());
        registry.add("nexora.jwt.secret", () -> "test-secret-that-is-plenty-long-for-hs256-jwt-signing-tests-123456");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private String registerAndGetToken(String email, String name) throws Exception {
        String body = """
                {"email":"%s","password":"StrongPassword123!","displayName":"%s"}
                """.formatted(email, name);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private String uploadFile(String token, String name, String content) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", name, "text/plain", content.getBytes());
        MvcResult result = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(file)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private JsonNode mintSignedUrl(String token, String fileId, String purpose) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/files/" + fileId + "/signed-url")
                        .header("Authorization", "Bearer " + token)
                        .param("purpose", purpose))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void signedTokenIsScopedToOwnerFileAndPurposeAndRespectsTrash() throws Exception {
        String aliceToken = registerAndGetToken("media-alice@example.com", "Alice");
        String bobToken = registerAndGetToken("media-bob@example.com", "Bob");

        String aliceFileA = uploadFile(aliceToken, "alice-a.txt", "Alice secret A");
        String aliceFileB = uploadFile(aliceToken, "alice-b.txt", "Alice secret B");
        String bobFile = uploadFile(bobToken, "bob.txt", "Bob secret");

        // Bob cannot mint a signed URL for Alice's file
        mockMvc.perform(post("/api/v1/files/" + aliceFileA + "/signed-url")
                        .header("Authorization", "Bearer " + bobToken)
                        .param("purpose", "view"))
                .andExpect(status().isNotFound());

        // Alice mints a view token for aliceFileA
        JsonNode signed = mintSignedUrl(aliceToken, aliceFileA, "view");
        String mediaToken = signed.get("token").asText();

        // Works without Authorization header (full and Range 206)
        mockMvc.perform(get("/api/v1/media/" + aliceFileA + "/view")
                        .param("token", mediaToken))
                .andExpect(status().isOk())
                .andExpect(content().string("Alice secret A"));

        mockMvc.perform(get("/api/v1/media/" + aliceFileA + "/view")
                        .param("token", mediaToken)
                        .header(HttpHeaders.RANGE, "bytes=0-4"))
                .andExpect(status().isPartialContent())
                .andExpect(content().string("Alice"));

        // Cannot reuse token for another file belonging to Alice OR Bob
        mockMvc.perform(get("/api/v1/media/" + aliceFileB + "/view")
                        .param("token", mediaToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/media/" + bobFile + "/view")
                        .param("token", mediaToken))
                .andExpect(status().isForbidden());

        // Cannot reuse view token for download or thumb
        mockMvc.perform(get("/api/v1/media/" + aliceFileA + "/download")
                        .param("token", mediaToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/media/" + aliceFileA + "/thumb")
                        .param("token", mediaToken))
                .andExpect(status().isForbidden());

        // Cannot use signed media token as Bearer token on regular API endpoints
        mockMvc.perform(get("/api/v1/files")
                        .header("Authorization", "Bearer " + mediaToken))
                .andExpect(status().isUnauthorized());

        // Trashing the file invalidates both minting and previously issued signed tokens
        mockMvc.perform(delete("/api/v1/files/" + aliceFileA)
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/media/" + aliceFileA + "/view")
                        .param("token", mediaToken))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/files/" + aliceFileA + "/signed-url")
                        .header("Authorization", "Bearer " + aliceToken)
                        .param("purpose", "view"))
                .andExpect(status().isNotFound());
    }
}
