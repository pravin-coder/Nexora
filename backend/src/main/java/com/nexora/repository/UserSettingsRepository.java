package com.nexora.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public class UserSettingsRepository {
    private final JdbcTemplate jdbc;

    public record UserSettingsRow(
            String userId,
            String theme,
            int uploadConcurrency,
            boolean notificationsEnabled,
            Instant updatedAt
    ) {}

    public UserSettingsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UserSettingsRow> findByUserId(String userId) {
        List<UserSettingsRow> rows = jdbc.query(
                "SELECT user_id, theme, upload_concurrency, notifications_enabled, updated_at FROM user_settings WHERE user_id = ?",
                (rs, rowNum) -> new UserSettingsRow(
                        rs.getString("user_id"),
                        rs.getString("theme"),
                        rs.getInt("upload_concurrency"),
                        rs.getInt("notifications_enabled") == 1,
                        Instant.parse(rs.getString("updated_at"))
                ),
                userId
        );
        return rows.stream().findFirst();
    }

    public UserSettingsRow getOrDefault(String userId) {
        return findByUserId(userId)
                .orElseGet(() -> new UserSettingsRow(userId, "light", 1, true, Instant.now()));
    }

    public void upsert(String userId, String theme, int uploadConcurrency, boolean notificationsEnabled) {
        String now = Instant.now().toString();
        jdbc.update("""
                INSERT INTO user_settings (user_id, theme, upload_concurrency, notifications_enabled, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(user_id) DO UPDATE SET
                    theme = excluded.theme,
                    upload_concurrency = excluded.upload_concurrency,
                    notifications_enabled = excluded.notifications_enabled,
                    updated_at = excluded.updated_at
                """,
                userId,
                theme,
                uploadConcurrency,
                notificationsEnabled ? 1 : 0,
                now
        );
    }
}
