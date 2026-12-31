package com.nexora.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public class RefreshTokenRepository {
    private final JdbcTemplate jdbc;

    public record RefreshTokenRow(String id, String userId, String tokenHash, Instant expiresAt, boolean revoked) {}

    public RefreshTokenRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(String id, String userId, String tokenHash, Instant expiresAt) {
        jdbc.update("""
                INSERT INTO refresh_tokens (id, user_id, token_hash, expires_at, revoked, created_at)
                VALUES (?, ?, ?, ?, 0, ?)
                """,
                id, userId, tokenHash, expiresAt.toString(), Instant.now().toString()
        );
    }

    /**
     * Atomically inserts a rotated refresh token only if the account is still enabled
     * and its token_version matches the version read before rotation.
     */
    public int insertIfEnabledAndTokenVersion(
            String id,
            String userId,
            String tokenHash,
            Instant expiresAt,
            int expectedTokenVersion
    ) {
        return jdbc.update("""
                INSERT INTO refresh_tokens (id, user_id, token_hash, expires_at, revoked, created_at)
                SELECT ?, id, ?, ?, 0, ?
                FROM users
                WHERE id = ? AND enabled = 1 AND token_version = ?
                """,
                id, tokenHash, expiresAt.toString(), Instant.now().toString(), userId, expectedTokenVersion
        );
    }

    public int revokeIfActive(String id) {
        return jdbc.update("UPDATE refresh_tokens SET revoked = 1 WHERE id = ? AND revoked = 0", id);
    }

    public Optional<RefreshTokenRow> findByHash(String tokenHash) {
        List<RefreshTokenRow> rows = jdbc.query(
                "SELECT id, user_id, token_hash, expires_at, revoked FROM refresh_tokens WHERE token_hash = ?",
                (rs, rowNum) -> new RefreshTokenRow(
                        rs.getString("id"),
                        rs.getString("user_id"),
                        rs.getString("token_hash"),
                        Instant.parse(rs.getString("expires_at")),
                        rs.getInt("revoked") == 1
                ),
                tokenHash
        );
        return rows.stream().findFirst();
    }

    public void revokeById(String id) {
        jdbc.update("UPDATE refresh_tokens SET revoked = 1 WHERE id = ?", id);
    }

    public void revokeByHash(String tokenHash) {
        jdbc.update("UPDATE refresh_tokens SET revoked = 1 WHERE token_hash = ?", tokenHash);
    }

    public void revokeAllForUser(String userId) {
        jdbc.update("UPDATE refresh_tokens SET revoked = 1 WHERE user_id = ?", userId);
    }
}
