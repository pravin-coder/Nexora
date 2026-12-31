package com.nexora.config;

import com.nexora.model.UserRecord;
import com.nexora.repository.UserRepository;
import com.nexora.service.StoragePathService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Component
public class AdminBootstrapRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);
    private static final int MIN_PASSWORD_LENGTH = 12;
    private static final List<String> DISALLOWED_PASSWORD_MARKERS = List.of(
            "change_me",
            "changeme",
            "placeholder",
            "admin123",
            "password123"
    );

    private final NexoraProperties properties;
    private final Environment environment;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final StoragePathService storagePathService;

    public AdminBootstrapRunner(
            NexoraProperties properties,
            Environment environment,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            StoragePathService storagePathService
    ) {
        this.properties = properties;
        this.environment = environment;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.storagePathService = storagePathService;
    }

    @Override
    public void run(ApplicationArguments args) {
        storagePathService.ensureBaseDirectories();

        String email = properties.getBootstrapAdmin().getEmail();
        String password = properties.getBootstrapAdmin().getPassword();
        if (email == null || email.isBlank() || password == null || password.isBlank()) {
            log.info("Skipping initial admin bootstrap: ADMIN_EMAIL or ADMIN_PASSWORD not set.");
            return;
        }
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        if (userRepository.findByEmail(normalizedEmail).isPresent()) {
            return;
        }

        if (isPlaceholderOrWeakPassword(password)) {
            List<String> profiles = Arrays.stream(environment.getActiveProfiles())
                    .map(p -> p.toLowerCase(Locale.ROOT))
                    .toList();
            boolean isDevOrTest = profiles.contains("dev") || profiles.contains("test");
            if (!isDevOrTest && profiles.contains("prod")) {
                throw new IllegalStateException(
                        "ADMIN_PASSWORD is weak or uses a placeholder value. Set a strong password (>= "
                                + MIN_PASSWORD_LENGTH + " chars, e.g. openssl rand -base64 24) before starting in prod."
                );
            }
            log.warn("Skipping initial admin bootstrap for {}: ADMIN_PASSWORD is weak or uses a placeholder value.", normalizedEmail);
            return;
        }

        String userId = UUID.randomUUID().toString();
        String storageUuid = UUID.randomUUID().toString();
        Instant now = Instant.now();
        UserRecord admin = new UserRecord(
                userId,
                normalizedEmail,
                passwordEncoder.encode(password),
                "Nexora Admin",
                "ROLE_ADMIN",
                storageUuid,
                properties.getDefaultUserQuotaBytes() * 5L,
                0L,
                true,
                0,
                now,
                now
        );
        userRepository.insert(admin);
        storagePathService.provisionUserRoot(storageUuid);
        log.info("Bootstrapped initial ROLE_ADMIN account: {}", normalizedEmail);
    }

    public static boolean isPlaceholderOrWeakPassword(String password) {
        if (password == null || password.isBlank()) {
            return true;
        }
        String trimmed = password.trim();
        if (trimmed.length() < MIN_PASSWORD_LENGTH) {
            return true;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String marker : DISALLOWED_PASSWORD_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }
}
