package com.nexora.repository;

import com.nexora.model.UserRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public class UserRepository {
    private final JdbcTemplate jdbc;

    private static final RowMapper<UserRecord> ROW_MAPPER = (rs, rowNum) -> new UserRecord(
            rs.getString("id"),
            rs.getString("email"),
            rs.getString("password_hash"),
            rs.getString("display_name"),
            rs.getString("role"),
            rs.getString("storage_uuid"),
            rs.getLong("quota_bytes"),
            rs.getLong("used_bytes"),
            rs.getInt("enabled") == 1,
            rs.getInt("token_version"),
            Instant.parse(rs.getString("created_at")),
            Instant.parse(rs.getString("updated_at"))
    );

    public UserRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UserRecord user) {
        jdbc.update("""
                INSERT INTO users (
                    id, email, password_hash, display_name, role, storage_uuid,
                    quota_bytes, used_bytes, enabled, token_version, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                user.id(), user.email(), user.passwordHash(), user.displayName(),
                user.role(), user.storageUuid(), user.quotaBytes(), user.usedBytes(),
                user.enabled() ? 1 : 0, user.tokenVersion(),
                user.createdAt().toString(), user.updatedAt().toString()
        );
    }

    public Optional<UserRecord> findByEmail(String email) {
        List<UserRecord> rows = jdbc.query(
                "SELECT * FROM users WHERE email = ?",
                ROW_MAPPER,
                email.trim().toLowerCase()
        );
        return rows.stream().findFirst();
    }

    public Optional<UserRecord> findById(String id) {
        List<UserRecord> rows = jdbc.query(
                "SELECT * FROM users WHERE id = ?",
                ROW_MAPPER,
                id
        );
        return rows.stream().findFirst();
    }

    public List<UserRecord> findAll() {
        return jdbc.query("SELECT * FROM users ORDER BY created_at DESC", ROW_MAPPER);
    }

    public void adjustUsedBytes(String userId, long delta) {
        jdbc.update("""
                UPDATE users
                SET used_bytes = MAX(0, used_bytes + ?), updated_at = ?
                WHERE id = ?
                """,
                delta, Instant.now().toString(), userId
        );
    }

    /**
     * Atomically reserves quota bytes inside a single conditional UPDATE.
     * SQLite serializes write statements, preventing concurrent uploads from overcommitting quota.
     */
    public boolean tryReserveQuota(String userId, long bytes) {
        if (bytes < 0) {
            return false;
        }
        int updated = jdbc.update("""
                UPDATE users
                SET used_bytes = used_bytes + ?, updated_at = ?
                WHERE id = ? AND (used_bytes + ?) <= quota_bytes
                """,
                bytes, Instant.now().toString(), userId, bytes
        );
        return updated == 1;
    }

    public void releaseQuota(String userId, long bytes) {
        if (bytes > 0) {
            adjustUsedBytes(userId, -bytes);
        }
    }

    public void setUsedBytes(String userId, long usedBytes) {
        jdbc.update(
                "UPDATE users SET used_bytes = ?, updated_at = ? WHERE id = ?",
                Math.max(0L, usedBytes), Instant.now().toString(), userId
        );
    }

    public void updateQuotaAndEnabled(String userId, Long quotaBytes, Boolean enabled) {
        if (quotaBytes != null) {
            jdbc.update(
                    "UPDATE users SET quota_bytes = ?, updated_at = ? WHERE id = ?",
                    quotaBytes, Instant.now().toString(), userId
            );
        }
        if (enabled != null) {
            jdbc.update(
                    "UPDATE users SET enabled = ?, updated_at = ? WHERE id = ?",
                    enabled ? 1 : 0, Instant.now().toString(), userId
            );
        }
    }

    public void updatePasswordHash(String userId, String passwordHash) {
        jdbc.update(
                "UPDATE users SET password_hash = ?, updated_at = ? WHERE id = ?",
                passwordHash, Instant.now().toString(), userId
        );
    }

    /**
     * Atomically updates the password hash and increments token_version only when the
     * account is still enabled and both password_hash and token_version match the snapshot.
     */
    public int updatePasswordIfEnabledAndMatches(
            String userId,
            String expectedPasswordHash,
            int expectedTokenVersion,
            String newPasswordHash
    ) {
        return jdbc.update("""
                UPDATE users
                SET password_hash = ?, token_version = token_version + 1, updated_at = ?
                WHERE id = ? AND enabled = 1 AND password_hash = ? AND token_version = ?
                """,
                newPasswordHash, Instant.now().toString(), userId, expectedPasswordHash, expectedTokenVersion
        );
    }

    public void incrementTokenVersion(String userId) {
        jdbc.update(
                "UPDATE users SET token_version = token_version + 1, updated_at = ? WHERE id = ?",
                Instant.now().toString(), userId
        );
    }

    public long countUsers() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM users", Long.class);
        return count == null ? 0L : count;
    }

    public long totalUsedBytes() {
        Long total = jdbc.queryForObject("SELECT COALESCE(SUM(used_bytes), 0) FROM users", Long.class);
        return total == null ? 0L : total;
    }
}
