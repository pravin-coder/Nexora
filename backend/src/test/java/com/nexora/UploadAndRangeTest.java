package com.nexora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.repository.UploadSessionRepository;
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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class UploadAndRangeTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("upload-range-test.db"));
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

    private record AuthSession(String token, String userId) {}

    private AuthSession register(String email, String name) throws Exception {
        String body = """
                {"email":"%s","password":"StrongPassword123!","displayName":"%s"}
                """.formatted(email, name);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return new AuthSession(json.get("accessToken").asText(), json.get("user").get("id").asText());
    }

    private String initUpload(String token, String fileName, long totalSize, int totalChunks) throws Exception {
        String body = """
                {"fileName":"%s","mimeType":"text/plain","totalSize":%d,"totalChunks":%d}
                """.formatted(fileName, totalSize, totalChunks);
        MvcResult result = mockMvc.perform(post("/api/v1/uploads/init")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    @Test
    void chunkedUploadAssemblesAndCleansTempArtifacts() throws Exception {
        AuthSession session = register("chunk-ok@example.com", "Chunk Ok");
        byte[] part0 = "Hello, ".getBytes(StandardCharsets.UTF_8);
        byte[] part1 = "Nexora!".getBytes(StandardCharsets.UTF_8);
        String sessionId = initUpload(session.token(), "greeting.txt", part0.length + part1.length, 2);

        mockMvc.perform(put("/api/v1/uploads/" + sessionId + "/chunks/0")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(part0))
                .andExpect(status().isOk());

        mockMvc.perform(put("/api/v1/uploads/" + sessionId + "/chunks/1")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(part1))
                .andExpect(status().isOk());

        MvcResult complete = mockMvc.perform(post("/api/v1/uploads/" + sessionId + "/complete")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sizeBytes").value(part0.length + part1.length))
                .andReturn();

        String fileId = objectMapper.readTree(complete.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(get("/api/v1/files/" + fileId + "/download")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(content().string("Hello, Nexora!"));

        // Chunk directory and staging files must be cleaned up.
        assertFalse(Files.exists(tempDir.resolve("tmp/chunks/" + sessionId)));
        assertNoTempStagingFiles();
    }

    @Test
    void chunkedUploadRejectsSizeMismatchAndCleansUp() throws Exception {
        AuthSession session = register("chunk-mismatch@example.com", "Mismatch");
        byte[] part0 = "short".getBytes(StandardCharsets.UTF_8);
        // Declare 100 bytes but upload only 5 bytes.
        String sessionId = initUpload(session.token(), "bad.txt", 100L, 1);

        mockMvc.perform(put("/api/v1/uploads/" + sessionId + "/chunks/0")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(part0))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/uploads/" + sessionId + "/complete")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isBadRequest());

        assertFalse(Files.exists(tempDir.resolve("tmp/chunks/" + sessionId)));
        assertNoTempStagingFiles();
        assertEquals("FAILED", uploadSessionRepository.findByIdAndOwner(sessionId, session.userId()).orElseThrow().status());

        // No file record should have been created.
        mockMvc.perform(get("/api/v1/files")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void chunkedUploadDetectsMissingChunkFileOnDiskAndCleansUp() throws Exception {
        AuthSession session = register("chunk-missing@example.com", "Missing");
        byte[] part0 = "part0".getBytes(StandardCharsets.UTF_8);
        byte[] part1 = "part1".getBytes(StandardCharsets.UTF_8);
        String sessionId = initUpload(session.token(), "missing.txt", part0.length + part1.length, 2);

        mockMvc.perform(put("/api/v1/uploads/" + sessionId + "/chunks/0")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(part0))
                .andExpect(status().isOk());

        mockMvc.perform(put("/api/v1/uploads/" + sessionId + "/chunks/1")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(part1))
                .andExpect(status().isOk());

        // Simulate missing chunk file on disk despite DB metadata recording it.
        Files.deleteIfExists(tempDir.resolve("tmp/chunks/" + sessionId + "/chunk_1.part"));

        mockMvc.perform(post("/api/v1/uploads/" + sessionId + "/complete")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isBadRequest());

        assertFalse(Files.exists(tempDir.resolve("tmp/chunks/" + sessionId)));
        assertNoTempStagingFiles();
        assertEquals("FAILED", uploadSessionRepository.findByIdAndOwner(sessionId, session.userId()).orElseThrow().status());
    }

    @Test
    void rangeRequestsHandleValidAndMalformedHeadersStrictly() throws Exception {
        AuthSession session = register("range@example.com", "Range");
        byte[] payload = "0123456789ABCDEFGH".getBytes(StandardCharsets.UTF_8); // 18 bytes
        MockMultipartFile file = new MockMultipartFile("file", "range.txt", "text/plain", payload);

        MvcResult uploadResult = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(file)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String fileId = objectMapper.readTree(uploadResult.getResponse().getContentAsString()).get("id").asText();

        // Valid explicit range
        mockMvc.perform(get("/api/v1/files/" + fileId + "/download")
                        .header("Authorization", "Bearer " + session.token())
                        .header(HttpHeaders.RANGE, "bytes=0-4"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 0-4/18"))
                .andExpect(content().string("01234"));

        // Valid suffix range
        mockMvc.perform(get("/api/v1/files/" + fileId + "/download")
                        .header("Authorization", "Bearer " + session.token())
                        .header(HttpHeaders.RANGE, "bytes=-4"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 14-17/18"))
                .andExpect(content().string("EFGH"));

        // Valid open-ended range
        mockMvc.perform(get("/api/v1/files/" + fileId + "/download")
                        .header("Authorization", "Bearer " + session.token())
                        .header(HttpHeaders.RANGE, "bytes=15-"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 15-17/18"))
                .andExpect(content().string("FGH"));

        String[] invalidRanges = {
                "bytes=abc-def",
                "items=0-5",
                "bytes=10-5",
                "bytes=0-2,4-6",
                "bytes=-",
                "bytes=999-1000",
                "bytes=+0-4",
                "bytes=0--5"
        };

        for (String invalid : invalidRanges) {
            mockMvc.perform(get("/api/v1/files/" + fileId + "/download")
                            .header("Authorization", "Bearer " + session.token())
                            .header(HttpHeaders.RANGE, invalid))
                    .andExpect(status().isRequestedRangeNotSatisfiable())
                    .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes */18"));
        }
    }

    private void assertNoTempStagingFiles() throws Exception {
        Path tmp = tempDir.resolve("tmp");
        if (!Files.isDirectory(tmp)) return;
        try (Stream<Path> stream = Files.list(tmp)) {
            assertTrue(
                    stream.noneMatch(p -> p.getFileName().toString().startsWith("nx-asm-")),
                    "Expected no leftover nx-asm-* staging files"
            );
        }
    }
}
