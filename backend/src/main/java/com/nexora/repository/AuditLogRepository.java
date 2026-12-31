package com.nexora.repository;

import com.nexora.model.AuditLogRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public class AuditLogRepository {
    private final JdbcTemplate jdbc;

    public AuditLogRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void log(String actorUserId, String actorEmail, String action,
                    String targetType, String targetId, String details, String ipAddress) {
        jdbc.update("""
                INSERT INTO audit_logs (
                    actor_user_id, actor_email, action, target_type, target_id,
                    details, ip_address, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                actorUserId, actorEmail, action, targetType, targetId,
                details, ipAddress, Instant.now().toString()
        );
    }

    public List<AuditLogRecord> findRecent(int limit) {
        return jdbc.query(
                "SELECT * FROM audit_logs ORDER BY id DESC LIMIT ?",
                (rs, rowNum) -> new AuditLogRecord(
                        rs.getLong("id"),
                        rs.getString("actor_user_id"),
                        rs.getString("actor_email"),
                        rs.getString("action"),
                        rs.getString("target_type"),
                        rs.getString("target_id"),
                        rs.getString("details"),
                        rs.getString("ip_address"),
                        Instant.parse(rs.getString("created_at"))
                ),
                Math.min(Math.max(limit, 1), 200)
        );
    }
}
