package com.nexora;

import com.nexora.config.AdminBootstrapRunner;
import com.nexora.controller.ClientIpResolver;
import com.nexora.model.AuditLogRecord;
import com.nexora.repository.AuditLogRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TrustedProxyAndAdminBootstrapTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("proxy-admin-test.db"));
        registry.add("nexora.storage-root", () -> tempDir.resolve("storage").toString());
        registry.add("nexora.temp-dir", () -> tempDir.resolve("tmp").toString());
        registry.add("nexora.jwt.secret", () -> "test-secret-that-is-plenty-long-for-hs256-jwt-signing-tests-123456");
        registry.add("nexora.trusted-proxies", () -> "127.0.0.1,::1,172.16.0.0/12");
        registry.add("nexora.rate-limit-auth-rpm", () -> "2");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Test
    void rejectsBlankWeakOrPlaceholderAdminPasswords() {
        assertTrue(AdminBootstrapRunner.isPlaceholderOrWeakPassword(null));
        assertTrue(AdminBootstrapRunner.isPlaceholderOrWeakPassword("   "));
        assertTrue(AdminBootstrapRunner.isPlaceholderOrWeakPassword("short"));
        assertTrue(AdminBootstrapRunner.isPlaceholderOrWeakPassword("CHANGE_ME_BEFORE_PROD"));
        assertTrue(AdminBootstrapRunner.isPlaceholderOrWeakPassword("ChangeMeAdminPassword123!"));
        assertTrue(AdminBootstrapRunner.isPlaceholderOrWeakPassword("my-placeholder-pass-1234"));
        assertFalse(AdminBootstrapRunner.isPlaceholderOrWeakPassword("Xk9#mP2vL8!qR4wZ7nT5"));
    }

    @Test
    void matchesDockerBridgeCidrAndPrefersTrustedProxyHeaders() {
        List<String> trusted = List.of("127.0.0.1", "172.16.0.0/12");
        assertTrue(ClientIpResolver.isTrustedProxy("172.18.0.5", trusted));
        assertFalse(ClientIpResolver.isTrustedProxy("203.0.113.5", trusted));

        MockHttpServletRequest fromProxyWithRealIp = new MockHttpServletRequest();
        fromProxyWithRealIp.setRemoteAddr("172.18.0.5");
        fromProxyWithRealIp.addHeader("X-Real-IP", "203.0.113.42");
        fromProxyWithRealIp.addHeader("X-Forwarded-For", "1.1.1.1, 203.0.113.42");
        assertEquals("203.0.113.42", ClientIpResolver.resolve(fromProxyWithRealIp, trusted));

        MockHttpServletRequest fromUntrusted = new MockHttpServletRequest();
        fromUntrusted.setRemoteAddr("198.51.100.9");
        fromUntrusted.addHeader("X-Real-IP", "203.0.113.42");
        fromUntrusted.addHeader("X-Forwarded-For", "203.0.113.42");
        assertEquals("198.51.100.9", ClientIpResolver.resolve(fromUntrusted, trusted));
    }

    @Test
    void auditLogAndRateLimiterShareSameTrustedProxyResolvedIp() throws Exception {
        // 1st auth request from trusted Docker bridge peer (172.18.0.5) representing real client 203.0.113.42
        mockMvc.perform(post("/api/v1/auth/register")
                        .with(req -> { req.setRemoteAddr("172.18.0.5"); return req; })
                        .header("X-Real-IP", "203.0.113.42")
                        .header("X-Forwarded-For", "9.9.9.9, 203.0.113.42")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"proxy-audit@example.com","password":"StrongPassword123!","displayName":"Proxy"}
                                """))
                .andExpect(status().isCreated());

        AuditLogRecord entry = auditLogRepository.findRecent(10).stream()
                .filter(l -> "USER_REGISTER".equals(l.action()) && "proxy-audit@example.com".equals(l.actorEmail()))
                .findFirst()
                .orElseThrow();
        assertEquals("203.0.113.42", entry.ipAddress());

        // 2nd request from same real client IP succeeds (hits rate limit = 2)
        mockMvc.perform(post("/api/v1/auth/login")
                        .with(req -> { req.setRemoteAddr("172.18.0.5"); return req; })
                        .header("X-Real-IP", "203.0.113.42")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"proxy-audit@example.com","password":"StrongPassword123!"}
                                """))
                .andExpect(status().isOk());

        // 3rd request from same real client IP through trusted proxy is rate-limited (429)
        mockMvc.perform(post("/api/v1/auth/login")
                        .with(req -> { req.setRemoteAddr("172.18.0.5"); return req; })
                        .header("X-Real-IP", "203.0.113.42")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"proxy-audit@example.com","password":"StrongPassword123!"}
                                """))
                .andExpect(status().isTooManyRequests());

        // Request from a DIFFERENT real client IP through the same proxy peer is NOT blocked
        mockMvc.perform(post("/api/v1/auth/login")
                        .with(req -> { req.setRemoteAddr("172.18.0.5"); return req; })
                        .header("X-Real-IP", "203.0.113.99")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"proxy-audit@example.com","password":"StrongPassword123!"}
                                """))
                .andExpect(status().isOk());
    }
}
