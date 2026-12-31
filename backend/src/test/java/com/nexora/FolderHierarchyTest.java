package com.nexora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.model.FileItemRecord;
import com.nexora.repository.FileItemRepository;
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

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class FolderHierarchyTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("hierarchy-test.db"));
        registry.add("nexora.storage-root", () -> tempDir.resolve("storage").toString());
        registry.add("nexora.temp-dir", () -> tempDir.resolve("tmp").toString());
        registry.add("nexora.jwt.secret", () -> "test-secret-that-is-plenty-long-for-hs256-jwt-signing-tests-123456");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private FileItemRepository fileItemRepository;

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

    private String createFolder(String token, String name, String parentId) throws Exception {
        String body = parentId == null
                ? """
                  {"name":"%s"}
                  """.formatted(name)
                : """
                  {"name":"%s","parentId":"%s"}
                  """.formatted(name, parentId);
        MvcResult result = mockMvc.perform(post("/api/v1/files/folders")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private String uploadFile(String token, String name, String content, String parentId) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", name, "text/plain", content.getBytes());
        var req = multipart("/api/v1/files/upload")
                .file(file)
                .header("Authorization", "Bearer " + token);
        if (parentId != null) {
            req.param("parentId", parentId);
        }
        MvcResult result = mockMvc.perform(req)
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    @Test
    void rejectsMovingFolderIntoSelfOrDescendants() throws Exception {
        AuthSession session = register("cycle@example.com", "Cycle Tester");
        String rootA = createFolder(session.token(), "RootA", null);
        String childB = createFolder(session.token(), "ChildB", rootA);
        String grandchildC = createFolder(session.token(), "GrandchildC", childB);
        String siblingD = createFolder(session.token(), "SiblingD", null);

        // Moving folder into itself -> 400
        mockMvc.perform(patch("/api/v1/files/" + rootA)
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parentId":"%s"}
                                """.formatted(rootA)))
                .andExpect(status().isBadRequest());

        // Moving folder into direct child -> 400
        mockMvc.perform(patch("/api/v1/files/" + rootA)
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parentId":"%s"}
                                """.formatted(childB)))
                .andExpect(status().isBadRequest());

        // Moving folder into deeply nested descendant -> 400
        mockMvc.perform(patch("/api/v1/files/" + rootA)
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parentId":"%s"}
                                """.formatted(grandchildC)))
                .andExpect(status().isBadRequest());

        // Moving folder into unrelated sibling succeeds -> 200
        mockMvc.perform(patch("/api/v1/files/" + rootA)
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parentId":"%s"}
                                """.formatted(siblingD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parentId").value(siblingD));
    }

    @Test
    void cascadingTrashAndSelectiveRestorePreservePriorTrashState() throws Exception {
        AuthSession session = register("trash@example.com", "Trash Tester");
        String parent = createFolder(session.token(), "Parent", null);
        String child = createFolder(session.token(), "Child", parent);
        String activeInParent = uploadFile(session.token(), "active-parent.txt", "hello", parent);
        String activeInChild = uploadFile(session.token(), "active-child.txt", "world", child);
        String preTrashedFile = uploadFile(session.token(), "pre-trashed.txt", "old", parent);

        // Independently trash one file before trashing the parent folder
        mockMvc.perform(delete("/api/v1/files/" + preTrashedFile)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        // Trash the parent folder (should cascade to child, activeInParent, activeInChild)
        mockMvc.perform(delete("/api/v1/files/" + parent)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        assertTrue(item(parent, session.userId()).trashed());
        assertNull(item(parent, session.userId()).trashedByParentId());

        assertTrue(item(child, session.userId()).trashed());
        assertEquals(parent, item(child, session.userId()).trashedByParentId());

        assertTrue(item(activeInParent, session.userId()).trashed());
        assertEquals(parent, item(activeInParent, session.userId()).trashedByParentId());

        assertTrue(item(activeInChild, session.userId()).trashed());
        assertEquals(parent, item(activeInChild, session.userId()).trashedByParentId());

        // Pre-trashed file must keep its own independent trash state (trashedByParentId = null)
        assertTrue(item(preTrashedFile, session.userId()).trashed());
        assertNull(item(preTrashedFile, session.userId()).trashedByParentId());

        // Restore the parent folder
        mockMvc.perform(post("/api/v1/files/" + parent + "/restore")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk());

        assertFalse(item(parent, session.userId()).trashed());
        assertFalse(item(child, session.userId()).trashed());
        assertFalse(item(activeInParent, session.userId()).trashed());
        assertFalse(item(activeInChild, session.userId()).trashed());

        // Independently trashed file MUST stay trashed
        assertTrue(item(preTrashedFile, session.userId()).trashed());
        assertNull(item(preTrashedFile, session.userId()).trashedByParentId());

        // Trash again and permanently delete parent -> entire subtree removed cleanly
        mockMvc.perform(delete("/api/v1/files/" + parent)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/v1/files/" + parent + "?permanent=true")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isNoContent());

        assertTrue(fileItemRepository.findByIdAndOwner(parent, session.userId()).isEmpty());
        assertTrue(fileItemRepository.findByIdAndOwner(child, session.userId()).isEmpty());
        assertTrue(fileItemRepository.findByIdAndOwner(activeInParent, session.userId()).isEmpty());
        assertTrue(fileItemRepository.findByIdAndOwner(activeInChild, session.userId()).isEmpty());
        assertTrue(fileItemRepository.findByIdAndOwner(preTrashedFile, session.userId()).isEmpty());
    }

    private FileItemRecord item(String id, String ownerId) {
        return fileItemRepository.findByIdAndOwner(id, ownerId).orElseThrow();
    }
}
