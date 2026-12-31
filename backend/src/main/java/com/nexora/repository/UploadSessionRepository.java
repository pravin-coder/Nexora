package com.nexora.repository;

import com.nexora.model.UploadSessionRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Repository
public class UploadSessionRepository {
    private final JdbcTemplate jdbc;

    private static final RowMapper<UploadSessionRecord> ROW_MAPPER = (rs, rowNum) -> new UploadSessionRecord(
            rs.getString("id"),
            rs.getString("owner_id"),
            rs.getString("parent_id"),
            rs.getString("file_name"),
            rs.getString("mime_type"),
            rs.getLong("total_size"),
            rs.getInt("total_chunks"),
            rs.getString("uploaded_chunks"),
            rs.getString("status"),
            Instant.parse(rs.getString("created_at")),
            Instant.parse(rs.getString("expires_at"))
    );

    public UploadSessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UploadSessionRecord session) {
        jdbc.update("""
                INSERT INTO upload_sessions (
                    id, owner_id, parent_id, file_name, mime_type, total_size,
                    total_chunks, uploaded_chunks, status, created_at, expires_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                session.id(), session.ownerId(), session.parentId(), session.fileName(),
                session.mimeType(), session.totalSize(), session.totalChunks(),
                session.uploadedChunks(), session.status(),
                session.createdAt().toString(), session.expiresAt().toString()
        );
    }

    public Optional<UploadSessionRecord> findByIdAndOwner(String id, String ownerId) {
        List<UploadSessionRecord> rows = jdbc.query(
                "SELECT * FROM upload_sessions WHERE id = ? AND owner_id = ?",
                ROW_MAPPER,
                id, ownerId
        );
        return rows.stream().findFirst();
    }

    public void updateUploadedChunks(String id, String uploadedChunks) {
        jdbc.update("UPDATE upload_sessions SET uploaded_chunks = ? WHERE id = ?", uploadedChunks, id);
    }

    public void updateStatus(String id, String status) {
        jdbc.update("UPDATE upload_sessions SET status = ? WHERE id = ?", status, id);
    }

    public long countActive() {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM upload_sessions WHERE status = 'ACTIVE'",
                Long.class
        );
        return count == null ? 0L : count;
    }

    public int markExpiredSessions(Instant now) {
        return jdbc.update(
                "UPDATE upload_sessions SET status = 'EXPIRED' WHERE status = 'ACTIVE' AND expires_at < ?",
                now.toString()
        );
    }

    public Set<String> findActiveSessionIds() {
        List<String> ids = jdbc.query(
                "SELECT id FROM upload_sessions WHERE status = 'ACTIVE'",
                (rs, rowNum) -> rs.getString("id")
        );
        return new HashSet<>(ids);
    }
}
