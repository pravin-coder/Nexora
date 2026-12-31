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
                    total_chunks, uploaded_chunks, status, created_at, expires_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                session.id(), session.ownerId(), session.parentId(), session.fileName(),
                session.mimeType(), session.totalSize(), session.totalChunks(),
                session.uploadedChunks(), session.status(),
                session.createdAt().toString(), session.expiresAt().toString(),
                session.createdAt().toString()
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

    /**
     * Atomically updates uploaded_chunks using optimistic compare-and-swap so concurrent
     * chunk uploads do not overwrite each other's recorded indices from stale snapshots.
     */
    public int updateUploadedChunksIfActive(
            String id,
            String ownerId,
            String expectedUploadedChunks,
            String newUploadedChunks
    ) {
        return jdbc.update(
                "UPDATE upload_sessions SET uploaded_chunks = ?, updated_at = ? WHERE id = ? AND owner_id = ? AND status = 'ACTIVE' AND uploaded_chunks = ?",
                newUploadedChunks, Instant.now().toString(), id, ownerId, expectedUploadedChunks
        );
    }

    /**
     * Atomically claims an ACTIVE upload session for completion so concurrent
     * /complete calls cannot both assemble or delete the same chunk directory.
     */
    public int claimForCompletion(String id, String ownerId) {
        return jdbc.update(
                "UPDATE upload_sessions SET status = 'COMPLETING', updated_at = ? WHERE id = ? AND owner_id = ? AND status = 'ACTIVE'",
                Instant.now().toString(), id, ownerId
        );
    }

    /**
     * Renews the completion lease timestamp while an active assembly is running so
     * cleanup will not mark a healthy long-running completion as FAILED.
     */
    public int renewCompletionLease(String id, String ownerId) {
        return jdbc.update(
                "UPDATE upload_sessions SET updated_at = ? WHERE id = ? AND owner_id = ? AND status = 'COMPLETING'",
                Instant.now().toString(), id, ownerId
        );
    }

    public int updateStatusIfCurrent(String id, String expectedStatus, String newStatus) {
        return jdbc.update(
                "UPDATE upload_sessions SET status = ?, updated_at = ? WHERE id = ? AND status = ?",
                newStatus, Instant.now().toString(), id, expectedStatus
        );
    }

    public void updateStatus(String id, String status) {
        jdbc.update(
                "UPDATE upload_sessions SET status = ?, updated_at = ? WHERE id = ?",
                status, Instant.now().toString(), id
        );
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

    /**
     * Marks stale COMPLETING sessions (e.g., left behind by a crashed assembly) as FAILED
     * only after their completion lease has elapsed so active assemblies are never interrupted.
     */
    public int markStaleCompletingSessionsFailed(Instant staleBefore) {
        return jdbc.update(
                "UPDATE upload_sessions SET status = 'FAILED', updated_at = ? WHERE status = 'COMPLETING' AND COALESCE(updated_at, created_at) < ?",
                Instant.now().toString(),
                staleBefore.toString()
        );
    }

    public Set<String> findActiveSessionIds() {
        List<String> ids = jdbc.query(
                "SELECT id FROM upload_sessions WHERE status IN ('ACTIVE', 'COMPLETING')",
                (rs, rowNum) -> rs.getString("id")
        );
        return new HashSet<>(ids);
    }
}
