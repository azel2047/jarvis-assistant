package com.jarvis.dao;

import com.jarvis.database.DatabaseConnectionPool;
import com.jarvis.database.TransactionManager;
import com.jarvis.model.MemoryCategory;
import com.jarvis.model.MemoryItem;
import com.jarvis.util.JsonUtil;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class MemoryDao extends BaseDao {

    private final TransactionManager txManager;

    public MemoryDao(DatabaseConnectionPool pool) {
        super(pool);
        this.txManager = new TransactionManager(pool);
    }

    @Override
    public String tableName() {
        return "memories";
    }

    public MemoryItem upsertMemory(long userId, MemoryCategory category, String key, String content,
                                   int importance, String source, OffsetDateTime expiresAt) throws SQLException {
        String sql = """
                INSERT INTO memories (user_id, category, memory_key, content, importance, source, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, category, memory_key)
                DO UPDATE SET content = EXCLUDED.content,
                              importance = GREATEST(memories.importance, EXCLUDED.importance),
                              source = EXCLUDED.source,
                              expires_at = EXCLUDED.expires_at
                RETURNING id, user_id, category, memory_key, content, importance, source, expires_at, created_at, updated_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, category.name());
            ps.setString(3, key);
            ps.setString(4, content);
            ps.setInt(5, Math.min(10, Math.max(1, importance)));
            ps.setString(6, source == null ? "CONVERSATION" : source);
            if (expiresAt != null) {
                ps.setObject(7, expiresAt);
            } else {
                ps.setNull(7, Types.TIMESTAMP_WITH_TIMEZONE);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapMemory(rs);
            }
        }
    }

    public MemoryItem updateMemoryById(long memoryId, MemoryCategory category, String key, String content, int importance) throws SQLException {
        String sql = """
                UPDATE memories
                SET category = ?, memory_key = ?, content = ?, importance = ?
                WHERE id = ?
                RETURNING id, user_id, category, memory_key, content, importance, source, expires_at, created_at, updated_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, category.name());
            ps.setString(2, key);
            ps.setString(3, content);
            ps.setInt(4, Math.min(10, Math.max(1, importance)));
            ps.setLong(5, memoryId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapMemory(rs);
                }
                throw new SQLException("Memory id not found: " + memoryId);
            }
        }
    }

    public void deleteMemory(long memoryId) throws SQLException {
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM memories WHERE id = ?")) {
            ps.setLong(1, memoryId);
            ps.executeUpdate();
        }
    }

    public int purgeExpiredMemories(long userId) throws SQLException {
        String sql = "DELETE FROM memories WHERE user_id = ? AND expires_at IS NOT NULL AND expires_at < CURRENT_TIMESTAMP";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            return ps.executeUpdate();
        }
    }

    public Optional<MemoryItem> findById(long memoryId) throws SQLException {
        String sql = "SELECT id, user_id, category, memory_key, content, importance, source, expires_at, created_at, updated_at FROM memories WHERE id = ?";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, memoryId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapMemory(rs)) : Optional.empty();
            }
        }
    }

    public List<MemoryItem> listMemories(long userId, MemoryCategory categoryFilter) throws SQLException {
        String sql = categoryFilter == null
                ? "SELECT id, user_id, category, memory_key, content, importance, source, expires_at, created_at, updated_at FROM memories WHERE user_id = ? AND (expires_at IS NULL OR expires_at >= CURRENT_TIMESTAMP) ORDER BY importance DESC, updated_at DESC"
                : "SELECT id, user_id, category, memory_key, content, importance, source, expires_at, created_at, updated_at FROM memories WHERE user_id = ? AND category = ? AND (expires_at IS NULL OR expires_at >= CURRENT_TIMESTAMP) ORDER BY importance DESC, updated_at DESC";
        List<MemoryItem> items = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            if (categoryFilter != null) {
                ps.setString(2, categoryFilter.name());
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    items.add(mapMemory(rs));
                }
            }
        }
        return items;
    }

    public List<MemoryItem> searchKeyword(long userId, String query) throws SQLException {
        String sql = """
                SELECT id, user_id, category, memory_key, content, importance, source, expires_at, created_at, updated_at
                FROM memories
                WHERE user_id = ?
                  AND (expires_at IS NULL OR expires_at >= CURRENT_TIMESTAMP)
                  AND (LOWER(memory_key) LIKE LOWER(?) OR LOWER(content) LIKE LOWER(?) OR LOWER(category) LIKE LOWER(?))
                ORDER BY importance DESC, updated_at DESC
                LIMIT 30
                """;
        String like = "%" + (query == null ? "" : query.trim()) + "%";
        List<MemoryItem> items = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, like);
            ps.setString(3, like);
            ps.setString(4, like);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    items.add(mapMemory(rs));
                }
            }
        }
        return items;
    }

    public void upsertEmbedding(long memoryId, String modelName, float[] vector) throws SQLException {
        if (vector == null || vector.length == 0) {
            return;
        }
        String vectorJson = JsonUtil.toJson(vector);
        String sql = """
                INSERT INTO memory_embeddings (memory_id, embedding_model, dimensions, vector_json)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (memory_id)
                DO UPDATE SET embedding_model = EXCLUDED.embedding_model,
                              dimensions = EXCLUDED.dimensions,
                              vector_json = EXCLUDED.vector_json
                """;
        txManager.inTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, memoryId);
                ps.setString(2, modelName);
                ps.setInt(3, vector.length);
                ps.setString(4, vectorJson);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Map<Long, float[]> loadEmbeddingsForUser(long userId) throws SQLException {
        String sql = """
                SELECT e.memory_id, e.vector_json
                FROM memory_embeddings e
                JOIN memories m ON m.id = e.memory_id
                WHERE m.user_id = ? AND (m.expires_at IS NULL OR m.expires_at >= CURRENT_TIMESTAMP)
                """;
        Map<Long, float[]> map = new LinkedHashMap<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long memId = rs.getLong("memory_id");
                    String json = rs.getString("vector_json");
                    float[] vec = JsonUtil.fromJson(json, float[].class);
                    map.put(memId, vec);
                }
            }
        }
        return map;
    }

    private MemoryItem mapMemory(ResultSet rs) throws SQLException {
        return new MemoryItem(
                rs.getLong("id"),
                rs.getLong("user_id"),
                MemoryCategory.valueOf(rs.getString("category")),
                rs.getString("memory_key"),
                rs.getString("content"),
                rs.getInt("importance"),
                rs.getString("source"),
                rs.getObject("expires_at", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class)
        );
    }
}
