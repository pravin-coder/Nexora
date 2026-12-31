package com.nexora;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.controller.ClientIpResolver;
import com.nexora.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class SecurityRemediationTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("remediation-test.db"));
        registry.add("nexora.storage-root", () -> tempDir.resolve("storage").toString());
        registry.add("nexora.temp-dir", () -> tempDir.resolve("tmp").toString());
        registry.add("nexora.jwt.secret", () -> "test-secret-that-is-plenty-long-for-hs256-jwt-signing-tests-123456");
        registry.add("nexora.rate-limit-auth-rpm", () -> "4");
        registry.add("nexora.trusted-proxies", () -> "10.0.0.1");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    private record AuthSession(String token, String userId) {}

    private AuthSession register(String email, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .with(req -> { req.setRemoteAddr("198.51.100.10"); return req; })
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
    void forcesAttachmentAndNosniffForSvgAndHtmlUploadsEvenWhenDisguised() throws Exception {
        AuthSession session = register("xss@example.com", "XSS Tester");

        MockMultipartFile svg = new MockMultipartFile(
                "file",
                "exploit.svg",
                "image/png", // disguised MIME header
                "<svg xmlns='http://www.w3.org/2000/svg' onload='alert(1)'></svg>".getBytes(StandardCharsets.UTF_8)
        );
        MvcResult svgRes = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(svg)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String svgId = objectMapper.readTree(svgRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(get("/api/v1/files/" + svgId + "/download")
                        .param("inline", "true")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, startsWith("attachment;")))
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_OCTET_STREAM_VALUE))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "sandbox; default-src 'none'; frame-ancestors 'none'"));

        MockMultipartFile html = new MockMultipartFile(
                "file",
                "page.html",
                "text/html",
                "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8)
        );
        MvcResult htmlRes = mockMvc.perform(multipart("/api/v1/files/upload")
                        .file(html)
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String htmlId = objectMapper.readTree(htmlRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(get("/api/v1/files/" + htmlId + "/download")
                        .param("inline", "true")
                        .header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, startsWith("attachment;")))
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_OCTET_STREAM_VALUE))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
    }

    @Test
    void spoofedXForwardedForCannotBypassRateLimitOrSpoofTrustedProxyIp() throws Exception {
        // Direct unit check on ClientIpResolver
        MockHttpServletRequest untrusted = new MockHttpServletRequest();
        untrusted.setRemoteAddr("203.0.113.5");
        untrusted.addHeader("X-Forwarded-For", "1.2.3.4");
        untrusted.addHeader("X-Real-IP", "5.6.7.8");
        assertEquals("203.0.113.5", ClientIpResolver.resolve(untrusted, List.of("10.0.0.1")));

        MockHttpServletRequest trusted = new MockHttpServletRequest();
        trusted.setRemoteAddr("10.0.0.1");
        trusted.addHeader("X-Forwarded-For", "9.9.9.9, 198.51.100.77");
        assertEquals("198.51.100.77", ClientIpResolver.resolve(trusted, List.of("10.0.0.1")));

        // Integration check: unique spoofed X-Forwarded-For headers from an untrusted peer still hit 429
        int rateLimitedCount = 0;
        for (int i = 0; i < 6; i++) {
            int status = mockMvc.perform(post("/api/v1/auth/login")
                            .with(req -> { req.setRemoteAddr("203.0.113.99"); return req; })
                            .header("X-Forwarded-For", "192.0.2." + (i + 1))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"email":"nobody@example.com","password":"wrong"}
                                    """))
                    .andReturn()
                    .getResponse()
                    .getStatus();
            if (status == 429) {
                rateLimitedCount++;
            }
        }
        assertTrue(rateLimitedCount >= 1, "Expected spoofed X-Forwarded-For requests to be rate-limited (429)");
    }

    @Test
    void concurrentChunkedUploadsCannotExceedQuotaAtomically() throws Exception {
        AuthSession session = register("quota@example.com", "Quota Tester");
        // Set quota to 15 bytes; two 10-byte uploads must result in exactly one 201 and one 413.
        userRepository.updateQuotaAndEnabled(session.userId(), 15L, true);

        byte[] payload = "0123456789".getBytes(StandardCharsets.UTF_8); // 10 bytes
        String session1 = initChunked(session.token(), "one.bin", payload);
        String session2 = initChunked(session.token(), "two.bin", payload);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> f1 = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/uploads/" + session1 + "/complete")
                                .header("Authorization", "Bearer " + session.token()))
                        .andReturn().getResponse().getStatus();
            });
            Future<Integer> f2 = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/uploads/" + session2 + "/complete")
                                .header("Authorization", "Bearer " + session.token()))
                        .andReturn().getResponse().getStatus();
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            int s1 = f1.get(15, TimeUnit.SECONDS);
            int s2 = f2.get(15, TimeUnit.SECONDS);

            assertTrue((s1 == 201 && s2 == 413) || (s1 == 413 && s2 == 201),
                    "Expected exactly one 201 and one 413, got s1=" + s1 + ", s2=" + s2);
            assertEquals(10L, userRepository.findById(session.userId()).orElseThrow().usedBytes());
        } finally {
            pool.shutdownNow();
        }
    }

    private String initChunked(String token, String fileName, byte[] payload) throws Exception {
        MvcResult init = mockMvc.perform(post("/api/v1/uploads/init")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fileName":"%s","mimeType":"application/octet-stream","totalSize":%d,"totalChunks":1}
                                """.formatted(fileName, payload.length)))
                .andExpect(status().isCreated())
                .andReturn();
        String sessionId = objectMapper.readTree(init.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(put("/api/v1/uploads/" + sessionId + "/chunks/0")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(payload))
                .andExpect(status().isOk());

        return sessionId;
    }
}
