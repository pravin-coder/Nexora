package com.nexora.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class SsoIdentityRepository {
    private final JdbcTemplate jdbc;

    public record SsoIdentityRow(
            String id,
            String userId,
            String provider,
            String subject,
            String email,
            Instant createdAt
    ) {}

    public SsoIdentityRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<SsoIdentityRow> findByProviderAndSubject(String provider, String subject) {
        List<SsoIdentityRow> rows = jdbc.query(
                "SELECT id, user_id, provider, subject, email, created_at FROM sso_identities WHERE provider = ? AND subject = ?",
                (rs, rowNum) -> new SsoIdentityRow(
                        rs.getString("id"),
                        rs.getString("user_id"),
                        rs.getString("provider"),
                        rs.getString("subject"),
                        rs.getString("email"),
                        Instant.parse(rs.getString("created_at"))
                ),
                provider,
                subject
        );
        return rows.stream().findFirst();
    }

    public void link(String userId, String provider, String subject, String email) {
        jdbc.update("""
                INSERT INTO sso_identities (id, user_id, provider, subject, email, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT(provider, subject) DO NOTHING
                """,
                UUID.randomUUID().toString(),
                userId,
                provider,
                subject,
                email,
                Instant.now().toString()
        );
    }
}
