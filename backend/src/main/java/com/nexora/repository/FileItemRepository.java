package com.nexora.repository;

import com.nexora.model.FileItemRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

    public record FolderStats(long sizeBytes, Instant updatedAt) {}

    public Map<String, FolderStats> getFolderStats(String ownerId, List<String> folderIds) {
        List<String> ids = folderIds.stream().distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }

        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        String sql = """
                WITH RECURSIVE folder_contents(root_id, item_id, include_trashed) AS (
                    SELECT id, id, trashed FROM file_items
                    WHERE owner_id = ? AND is_folder = 1 AND id IN (%s)
                    UNION
                    SELECT fc.root_id, child.id, fc.include_trashed
                    FROM folder_contents fc
                    JOIN file_items child
                      ON child.owner_id = ? AND child.parent_id = fc.item_id
                     AND child.trashed = fc.include_trashed
                )
                SELECT fc.root_id,
                       COALESCE(SUM(CASE WHEN item.is_folder = 0 THEN item.size_bytes ELSE 0 END), 0) AS total_size,
                       (SELECT latest.updated_at
                        FROM folder_contents fc2
                        JOIN file_items latest ON latest.id = fc2.item_id
                        WHERE fc2.root_id = fc.root_id
                        ORDER BY julianday(latest.updated_at) DESC
                        LIMIT 1) AS latest_updated
                FROM folder_contents fc
                JOIN file_items item ON item.id = fc.item_id
                GROUP BY fc.root_id
                """.formatted(placeholders);
        List<Object> args = new ArrayList<>();
        args.add(ownerId);
        args.addAll(ids);
        args.add(ownerId);

        return jdbc.query(sql, rs -> {
            Map<String, FolderStats> result = new HashMap<>();
            while (rs.next()) {
                String updatedAt = rs.getString("latest_updated");
                result.put(
                        rs.getString("root_id"),
                        new FolderStats(
                                rs.getLong("total_size"),
                                updatedAt == null ? null : Instant.parse(updatedAt)
                        )
                );
            }
            return result;
        }, args.toArray());
    }

    public List<FileItemRecord> listPage(
            String ownerId,
            String parentId,
            boolean trashed,
            String query,
            boolean foldersOnly,
            String sortField,
            boolean descending,
            int limit,
            int offset
    ) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT * FROM file_items");
        sql.append(pageFilter(ownerId, parentId, trashed, query, foldersOnly, args));

        String sortColumn = switch (sortField) {
            case "size" -> "size_bytes";
            case "updated" -> "updated_at";
            default -> "LOWER(name)";
        };
        sql.append(" ORDER BY is_folder DESC, ")
                .append(sortColumn)
                .append(descending ? " DESC" : " ASC")
                .append(", LOWER(name) ASC, id ASC LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql.toString(), ROW_MAPPER, args.toArray());
    }

    public long countPage(
            String ownerId,
            String parentId,
            boolean trashed,
            String query,
            boolean foldersOnly
    ) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT COUNT(*) FROM file_items"
                + pageFilter(ownerId, parentId, trashed, query, foldersOnly, args);
        Long count = jdbc.queryForObject(sql, Long.class, args.toArray());
        return count == null ? 0L : count;
    }

    private static String pageFilter(
            String ownerId,
            String parentId,
            boolean trashed,
            String query,
            boolean foldersOnly,
            List<Object> args
    ) {
        StringBuilder where = new StringBuilder(" WHERE owner_id = ? AND trashed = ?");
        args.add(ownerId);
        args.add(trashed ? 1 : 0);

        boolean hasQuery = query != null && !query.isBlank();
        if (!trashed && !hasQuery) {
            if (parentId == null || parentId.isBlank()) {
                where.append(" AND parent_id IS NULL");
            } else {
                where.append(" AND parent_id = ?");
                args.add(parentId);
            }
        }
        if (foldersOnly) {
            where.append(" AND is_folder = 1");
        }
        if (hasQuery) {
            where.append(" AND LOWER(name) LIKE ? ESCAPE '\\'");
            args.add("%" + escapeLikePattern(query.trim().toLowerCase()) + "%");
        }
        return where.toString();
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

    public List<FileItemRecord> findChildrenByNames(String ownerId, String parentId, List<String> names) {
        List<String> uniqueNames = names.stream().distinct().toList();
        if (uniqueNames.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(uniqueNames.size(), "?"));
        String parentClause = parentId == null ? "parent_id IS NULL" : "parent_id = ?";
        String sql = "SELECT * FROM file_items WHERE owner_id = ? AND " + parentClause
                + " AND trashed = 0 AND name IN (" + placeholders + ")"
                + " ORDER BY is_folder DESC, LOWER(name) ASC";
        List<Object> args = new ArrayList<>();
        args.add(ownerId);
        if (parentId != null) {
            args.add(parentId);
        }
        args.addAll(uniqueNames);
        return jdbc.query(sql, ROW_MAPPER, args.toArray());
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

    public void updateFolderModifiedAt(String id, String ownerId, Instant timestamp) {
        jdbc.update(
                "UPDATE file_items SET updated_at = ? WHERE id = ? AND owner_id = ? AND is_folder = 1",
                timestamp.toString(), id, ownerId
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
