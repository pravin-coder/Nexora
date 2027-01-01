package com.nexora.repository;

import com.nexora.model.FileItemRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public class FileItemRepository {
    private final JdbcTemplate jdbc;

    private static final RowMapper<FileItemRecord> ROW_MAPPER = (rs, rowNum) -> {
        String takenAt = rs.getString("taken_at");
        String trashedAt = rs.getString("trashed_at");
        return new FileItemRecord(
                rs.getString("id"),
                rs.getString("owner_id"),
                rs.getString("parent_id"),
                rs.getString("name"),
                rs.getInt("is_folder") == 1,
                rs.getString("mime_type"),
                rs.getLong("size_bytes"),
                rs.getString("storage_rel_path"),
                rs.getString("thumbnail_rel_path"),
                rs.getString("thumbnail_status"),
                rs.getString("sha256"),
                takenAt == null ? null : Instant.parse(takenAt),
                rs.getInt("trashed") == 1,
                trashedAt == null ? null : Instant.parse(trashedAt),
                rs.getString("trashed_by_parent_id"),
                Instant.parse(rs.getString("created_at")),
                Instant.parse(rs.getString("updated_at"))
        );
    };

    public FileItemRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(FileItemRecord item) {
        jdbc.update("""
                INSERT INTO file_items (
                    id, owner_id, parent_id, name, is_folder, mime_type, size_bytes,
                    storage_rel_path, thumbnail_rel_path, thumbnail_status, sha256,
                    taken_at, trashed, trashed_at, trashed_by_parent_id, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                item.id(), item.ownerId(), item.parentId(), item.name(),
                item.folder() ? 1 : 0, item.mimeType(), item.sizeBytes(),
                item.storageRelPath(), item.thumbnailRelPath(), item.thumbnailStatus(),
                item.sha256(),
                item.takenAt() == null ? null : item.takenAt().toString(),
                item.trashed() ? 1 : 0,
                item.trashedAt() == null ? null : item.trashedAt().toString(),
                item.trashedByParentId(),
                item.createdAt().toString(), item.updatedAt().toString()
        );
    }

    public Optional<FileItemRecord> findByIdAndOwner(String id, String ownerId) {
        List<FileItemRecord> rows = jdbc.query(
                "SELECT * FROM file_items WHERE id = ? AND owner_id = ?",
                ROW_MAPPER,
                id, ownerId
        );
        return rows.stream().findFirst();
    }

    public List<FileItemRecord> listByParent(String ownerId, String parentId, boolean trashed) {
        if (trashed) {
            return jdbc.query(
                    "SELECT * FROM file_items WHERE owner_id = ? AND trashed = 1 ORDER BY is_folder DESC, trashed_at DESC",
                    ROW_MAPPER,
                    ownerId
            );
        }
        if (parentId == null) {
            return jdbc.query(
                    "SELECT * FROM file_items WHERE owner_id = ? AND parent_id IS NULL AND trashed = 0 ORDER BY is_folder DESC, LOWER(name) ASC",
                    ROW_MAPPER,
                    ownerId
            );
        }
        return jdbc.query(
                "SELECT * FROM file_items WHERE owner_id = ? AND parent_id = ? AND trashed = 0 ORDER BY is_folder DESC, LOWER(name) ASC",
                ROW_MAPPER,
                ownerId, parentId
        );
    }

    public List<FileItemRecord> searchByName(String ownerId, String query) {
        return searchByName(ownerId, query, false);
    }

    public List<FileItemRecord> searchByName(String ownerId, String query, boolean trashed) {
        String pattern = "%" + escapeLikePattern(query.trim().toLowerCase()) + "%";
        return jdbc.query(
                "SELECT * FROM file_items WHERE owner_id = ? AND trashed = ? AND LOWER(name) LIKE ? ESCAPE '\\' ORDER BY is_folder DESC, updated_at DESC LIMIT 200",
                ROW_MAPPER,
                ownerId, trashed ? 1 : 0, pattern
        );
    }

    private static String escapeLikePattern(String input) {
        return input
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    public List<FileItemRecord> findChildren(String ownerId, String parentId) {
        return jdbc.query(
                "SELECT * FROM file_items WHERE owner_id = ? AND parent_id = ?",
                ROW_MAPPER,
                ownerId, parentId
        );
    }

    public List<FileItemRecord> listMediaTimeline(String ownerId, int limit, int offset) {
        return jdbc.query("""
                SELECT * FROM file_items
                WHERE owner_id = ? AND trashed = 0 AND is_folder = 0
                  AND (mime_type LIKE 'image/%' OR mime_type LIKE 'video/%')
                ORDER BY COALESCE(taken_at, created_at) DESC
                LIMIT ? OFFSET ?
                """,
                ROW_MAPPER,
                ownerId, limit, offset
        );
    }

    public List<FileItemRecord> listAudioTimeline(String ownerId, int limit, int offset) {
        return jdbc.query("""
                SELECT * FROM file_items
                WHERE owner_id = ? AND trashed = 0 AND is_folder = 0
                  AND mime_type LIKE 'audio/%'
                ORDER BY updated_at DESC
                LIMIT ? OFFSET ?
                """,
                ROW_MAPPER,
                ownerId, limit, offset
        );
    }

    public long sumFileBytesByOwner(String ownerId) {
        Long total = jdbc.queryForObject(
                "SELECT COALESCE(SUM(size_bytes), 0) FROM file_items WHERE owner_id = ? AND is_folder = 0",
                Long.class,
                ownerId
        );
        return total == null ? 0L : total;
    }

    public record StorageCategoryBreakdown(
            long filesCount,
            long imagesBytes,
            long videosBytes,
            long audioBytes,
            long otherBytes
    ) {}

    public StorageCategoryBreakdown getStorageBreakdownByOwner(String ownerId) {
        return jdbc.queryForObject("""
                SELECT
                    COUNT(*) AS files_count,
                    COALESCE(SUM(CASE WHEN mime_type LIKE 'image/%' THEN size_bytes ELSE 0 END), 0) AS images_bytes,
                    COALESCE(SUM(CASE WHEN mime_type LIKE 'video/%' THEN size_bytes ELSE 0 END), 0) AS videos_bytes,
                    COALESCE(SUM(CASE WHEN mime_type LIKE 'audio/%' THEN size_bytes ELSE 0 END), 0) AS audio_bytes,
                    COALESCE(SUM(CASE WHEN mime_type IS NULL OR (
                        mime_type NOT LIKE 'image/%' AND mime_type NOT LIKE 'video/%' AND mime_type NOT LIKE 'audio/%'
                    ) THEN size_bytes ELSE 0 END), 0) AS other_bytes
                FROM file_items
                WHERE owner_id = ? AND is_folder = 0
                """,
                (rs, rowNum) -> new StorageCategoryBreakdown(
                        rs.getLong("files_count"),
                        rs.getLong("images_bytes"),
                        rs.getLong("videos_bytes"),
                        rs.getLong("audio_bytes"),
                        rs.getLong("other_bytes")
                ),
                ownerId
        );
    }

    public StorageCategoryBreakdown getGlobalStorageBreakdown() {
        return jdbc.queryForObject("""
                SELECT
                    COUNT(*) AS files_count,
                    COALESCE(SUM(CASE WHEN mime_type LIKE 'image/%' THEN size_bytes ELSE 0 END), 0) AS images_bytes,
                    COALESCE(SUM(CASE WHEN mime_type LIKE 'video/%' THEN size_bytes ELSE 0 END), 0) AS videos_bytes,
                    COALESCE(SUM(CASE WHEN mime_type LIKE 'audio/%' THEN size_bytes ELSE 0 END), 0) AS audio_bytes,
                    COALESCE(SUM(CASE WHEN mime_type IS NULL OR (
                        mime_type NOT LIKE 'image/%' AND mime_type NOT LIKE 'video/%' AND mime_type NOT LIKE 'audio/%'
                    ) THEN size_bytes ELSE 0 END), 0) AS other_bytes
                FROM file_items
                WHERE is_folder = 0
                """,
                (rs, rowNum) -> new StorageCategoryBreakdown(
                        rs.getLong("files_count"),
                        rs.getLong("images_bytes"),
                        rs.getLong("videos_bytes"),
                        rs.getLong("audio_bytes"),
                        rs.getLong("other_bytes")
                )
        );
    }

    public List<FileItemRecord> findAllByOwner(String ownerId, boolean includeTrashed) {
        if (includeTrashed) {
            return jdbc.query(
                    "SELECT * FROM file_items WHERE owner_id = ? ORDER BY is_folder DESC, LOWER(name) ASC",
                    ROW_MAPPER,
                    ownerId
            );
        }
        return jdbc.query(
                "SELECT * FROM file_items WHERE owner_id = ? AND trashed = 0 ORDER BY is_folder DESC, LOWER(name) ASC",
                ROW_MAPPER,
                ownerId
        );
    }

    public void updateNameAndParent(String id, String ownerId, String name, String parentId) {
        jdbc.update(
                "UPDATE file_items SET name = ?, parent_id = ?, updated_at = ? WHERE id = ? AND owner_id = ?",
                name, parentId, Instant.now().toString(), id, ownerId
        );
    }

    public void setTrashed(String id, String ownerId, boolean trashed) {
        setTrashed(id, ownerId, trashed, null, Instant.now());
    }

    public void setTrashed(String id, String ownerId, boolean trashed, String trashedByParentId, Instant timestamp) {
        jdbc.update(
                "UPDATE file_items SET trashed = ?, trashed_at = ?, trashed_by_parent_id = ?, updated_at = ? WHERE id = ? AND owner_id = ?",
                trashed ? 1 : 0,
                trashed ? timestamp.toString() : null,
                trashed ? trashedByParentId : null,
                timestamp.toString(),
                id,
                ownerId
        );
    }

    public int restoreChildrenTrashedByParent(String rootFolderId, String ownerId, Instant timestamp) {
        return jdbc.update(
                "UPDATE file_items SET trashed = 0, trashed_at = NULL, trashed_by_parent_id = NULL, updated_at = ? WHERE owner_id = ? AND trashed = 1 AND trashed_by_parent_id = ?",
                timestamp.toString(),
                ownerId,
                rootFolderId
        );
    }

    public Optional<String> findParentIdByIdAndOwner(String id, String ownerId) {
        List<String> rows = jdbc.query(
                "SELECT parent_id FROM file_items WHERE id = ? AND owner_id = ?",
                (rs, rowNum) -> rs.getString("parent_id"),
                id, ownerId
        );
        return rows.stream().findFirst();
    }

    public void updateThumbnail(String id, String relPath, String status) {
        jdbc.update(
                "UPDATE file_items SET thumbnail_rel_path = ?, thumbnail_status = ?, updated_at = ? WHERE id = ?",
                relPath, status, Instant.now().toString(), id
        );
    }

    public int deleteByIdAndOwner(String id, String ownerId) {
        return jdbc.update("DELETE FROM file_items WHERE id = ? AND owner_id = ?", id, ownerId);
    }

    public long countFiles() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM file_items WHERE is_folder = 0", Long.class);
        return count == null ? 0L : count;
    }
}
