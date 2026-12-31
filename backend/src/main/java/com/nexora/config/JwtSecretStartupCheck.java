package com.nexora.config;

import jakarta.annotation.PostConstruct;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

@Component
public class JwtSecretStartupCheck {
    private static final int MIN_SECRET_LENGTH = 32;
    private static final List<String> DISALLOWED_SUBSTRINGS = List.of(
            "change_me",
            "dev-only-insecure",
            "placeholder",
            "your-secret"
    );

    private final NexoraProperties properties;
    private final Environment environment;

    public JwtSecretStartupCheck(NexoraProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @PostConstruct
    public void validate() {
        List<String> profiles = Arrays.stream(environment.getActiveProfiles())
                .map(p -> p.toLowerCase(Locale.ROOT))
                .toList();

        boolean isDevOrTest = profiles.contains("dev") || profiles.contains("test");
        boolean isProd = profiles.contains("prod");
        if (isDevOrTest && !isProd) {
            return;
        }

        validateSecret(properties.getJwt().getSecret());
    }

    public static void validateSecret(String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET must be set to a strong non-empty value in production.");
        }
        String trimmed = secret.trim();
        if (trimmed.length() < MIN_SECRET_LENGTH) {
            throw new IllegalStateException("JWT_SECRET must be at least " + MIN_SECRET_LENGTH + " characters long.");
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String marker : DISALLOWED_SUBSTRINGS) {
            if (lower.contains(marker)) {
                throw new IllegalStateException(
                        "JWT_SECRET contains a placeholder value ('" + marker + "'). Generate a secure secret with: openssl rand -base64 64"
                );
            }
        }
    }
}
