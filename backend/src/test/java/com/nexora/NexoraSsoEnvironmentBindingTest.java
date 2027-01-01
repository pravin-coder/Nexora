package com.nexora;

import com.nexora.config.NexoraProperties;
import com.nexora.service.SsoService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "NEXORA_SSO_ENABLED=true",
        "NEXORA_SSO_PROVIDER=google",
        "NEXORA_SSO_CLIENT_ID=test-google-client-id",
        "NEXORA_SSO_CLIENT_SECRET=test-google-client-secret",
        "NEXORA_SSO_ISSUER_URI=https://accounts.google.com",
        "NEXORA_SSO_REDIRECT_URI=https://homeserver.tail9f57bb.ts.net/login/oauth2/code/google",
        "NEXORA_SSO_AUTO_LINK_BY_EMAIL=false"
})
class NexoraSsoEnvironmentBindingTest {
    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void configurePaths(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + tempDir.resolve("sso-env-binding.db"));
        registry.add("nexora.storage-root", () -> tempDir.resolve("storage").toString());
        registry.add("nexora.temp-dir", () -> tempDir.resolve("tmp").toString());
        registry.add("nexora.disk-reserve-bytes", () -> "0");
        registry.add("nexora.jwt.secret", () -> "test-secret-that-is-plenty-long-for-hs256-jwt-signing-tests-123456");
    }

    @Autowired
    private NexoraProperties properties;

    @Autowired
    private SsoService ssoService;

    @Test
    void bindsNexoraSsoEnvironmentVariablesAndEnablesGoogleDefaults() {
        NexoraProperties.Sso sso = properties.getSso();

        assertEquals("google", sso.getProvider());
        assertEquals("test-google-client-id", sso.getClientId());
        assertEquals("https://accounts.google.com", sso.getIssuerUri());
        assertEquals("https://homeserver.tail9f57bb.ts.net/login/oauth2/code/google", sso.getRedirectUri());
        assertFalse(sso.isAllowAccountLinkingByEmail());
        assertTrue(ssoService.getStatus().configured());
        assertTrue(ssoService.getStatus().enabled());
        assertEquals("Google", ssoService.getStatus().providerName());
    }
}
