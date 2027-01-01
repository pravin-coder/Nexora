package com.nexora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.repository.UserRepository;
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

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class CopyAndMediaTabsTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("copy-media-test.db"));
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

    private record AuthSession(String token, String userId) {}

    private AuthSession register(String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"StrongPassword123!","displayName":"Copy Tester"}
                                """.formatted(email)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return new AuthSession(json.get("accessToken").asText(), json.get("user").get("id").asText());
    }

    @Test
    void trueCopyDuplicatesFilePreservesContentEnforcesQuotaAndRecalculatesOnDelete() throws Exception {
        AuthSession session = register("copy-ok@example.com");
        byte[] content = "original-lossless-bytes-12345".getBytes(StandardCharsets.UTF_8);

        MockMultipartFile file = new MockMultipartFile("file", "report.txt", "text/plain", content);
        MvcResult upRes = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(file)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String sourceId = objectMapper.readTree(upRes.getResponse().getContentAsString()).get("id").asText();

        // Copy into same root folder (auto-renamed to report (copy).txt)
        MvcResult copyRes = mockMvc.perform(post("/api/v1/files/" + sourceId + "/copy")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("report (copy).txt"))
                .andReturn();
        String copyId = objectMapper.readTree(copyRes.getResponse().getContentAsString()).get("id").asText();
        assertNotEquals(sourceId, copyId);

        // Quota usage doubled
        assertEquals(content.length * 2L, userRepository.findById(session.userId()).orElseThrow().usedBytes());

        // Download copy matches exact original bytes
        mockMvc.perform(get("/api/v1/files/" + copyId + "/download")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(content().bytes(content));

        // Tighten quota to disallow a third copy
        userRepository.updateQuotaAndEnabled(session.userId(), content.length * 2L, true);
        mockMvc.perform(post("/api/v1/files/" + sourceId + "/copy")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isPayloadTooLarge());

        // Delete original permanently; copy remains intact and quota reconciles exactly
        mockMvc.perform(delete("/api/v1/files/" + sourceId)
                        .param("permanent", "true")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        assertEquals(content.length, userRepository.findById(session.userId()).orElseThrow().usedBytes());

        mockMvc.perform(get("/api/v1/files/" + copyId + "/download")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(content().bytes(content));
    }

    @Test
    void folderCopyRejectsSelfAndCopiesChildrenRecursively() throws Exception {
        AuthSession session = register("copy-folder@example.com");

        MvcResult folderRes = mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Archive"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String folderId = objectMapper.readTree(folderRes.getResponse().getContentAsString()).get("id").asText();

        // Copying a folder into itself must fail with 400
        mockMvc.perform(post("/api/v1/files/" + folderId + "/copy")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parentId":"%s"}
                                """.formatted(folderId)))
                .andExpect(status().isBadRequest());

        // Upload child file inside folder
        MockMultipartFile child = new MockMultipartFile("file", "notes.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(child)
                        .param("parentId", folderId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated());

        // Copy folder to root
        MvcResult copiedFolder = mockMvc.perform(post("/api/v1/files/" + folderId + "/copy")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"copyToRoot":true}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Archive (copy)"))
                .andReturn();
        String copiedFolderId = objectMapper.readTree(copiedFolder.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(get("/api/v1/files")
                        .param("parentId", copiedFolderId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("notes.txt"));
    }

    @Test
    void movingAndCopyingFilesBetweenFoldersUpdatesFolderMetadata() throws Exception {
        AuthSession session = register("move-copy-folders@example.com");
        String sampleId = createFolder(session, "sample");
        String destinationId = createFolder(session, "destination");
        byte[] content = "folder metadata".getBytes(StandardCharsets.UTF_8);

        MvcResult upload = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(new MockMultipartFile("file", "notes.txt", "text/plain", content))
                        .param("parentId", sampleId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String fileId = objectMapper.readTree(upload.getResponse().getContentAsString()).get("id").asText();

        MvcResult rootListing = mockMvc.perform(get("/api/v1/files")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode sample = findById(
                objectMapper.readTree(rootListing.getResponse().getContentAsString()), sampleId);
        assertEquals(content.length, sample.get("sizeBytes").asLong());
        assertTrue(
                java.time.Instant.parse(sample.get("updatedAt").asText())
                        .isAfter(java.time.Instant.parse(sample.get("createdAt").asText()))
        );

        mockMvc.perform(patch("/api/v1/files/" + fileId)
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parentId":"%s"}
                                """.formatted(destinationId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parentId").value(destinationId));

        mockMvc.perform(post("/api/v1/files/" + fileId + "/copy")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parentId":"%s"}
                                """.formatted(destinationId)))
                .andExpect(status().isCreated());

        MvcResult destinationListing = mockMvc.perform(get("/api/v1/files")
                        .param("parentId", destinationId)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andReturn();
        assertTrue(objectMapper.readTree(destinationListing.getResponse().getContentAsString())
                .findValuesAsText("name").contains("notes (copy).txt"));

        MvcResult updatedRootListing = mockMvc.perform(get("/api/v1/files")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode destination = findById(
                objectMapper.readTree(updatedRootListing.getResponse().getContentAsString()), destinationId);
        assertEquals(content.length * 2L, destination.get("sizeBytes").asLong());
    }

    @Test
    void photosAndAudioEndpointsFilterByMediaTypeAndExcludeTrashed() throws Exception {
        AuthSession session = register("media-tabs@example.com");

        MockMultipartFile img = new MockMultipartFile("file", "photo.jpg", "image/jpeg", new byte[]{1, 2, 3, 4});
        MockMultipartFile vid = new MockMultipartFile("file", "clip.mp4", "video/mp4", new byte[]{5, 6, 7, 8});
        MockMultipartFile aud = new MockMultipartFile("file", "song.mp3", "audio/mpeg", new byte[]{9, 10, 11, 12});
        MockMultipartFile doc = new MockMultipartFile("file", "readme.txt", "text/plain", "doc".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/v1/files/upload").file(img).header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated());
        mockMvc.perform(multipart("/api/v1/files/upload").file(vid).header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated());
        MvcResult audRes = mockMvc.perform(multipart("/api/v1/files/upload").file(aud).header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String audId = objectMapper.readTree(audRes.getResponse().getContentAsString()).get("id").asText();
        mockMvc.perform(multipart("/api/v1/files/upload").file(doc).header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated());

        // Photos/Videos returns 2 items (img + vid)
        mockMvc.perform(get("/api/v1/photos").header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        // Audio returns 1 item (song.mp3)
        mockMvc.perform(get("/api/v1/audio").header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("song.mp3"));

        // Trashing audio hides it from /api/v1/audio
        mockMvc.perform(delete("/api/v1/files/" + audId).header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/audio").header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    private String createFolder(AuthSession session, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"%s"}
                                """.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private JsonNode findById(JsonNode items, String id) {
        for (JsonNode item : items) {
            if (id.equals(item.get("id").asText())) {
                return item;
            }
        }
        fail("Expected item not found: " + id);
        return null;
    }
}
