package com.jarvis.dao;

import com.jarvis.database.DatabaseConnectionPool;
import com.jarvis.database.TransactionManager;
import com.jarvis.model.AIMode;
import com.jarvis.model.Conversation;
import com.jarvis.model.Message;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class ConversationDao extends BaseDao {

    private final TransactionManager txManager;

    public ConversationDao(DatabaseConnectionPool pool) {
        super(pool);
        this.txManager = new TransactionManager(pool);
    }

    @Override
    public String tableName() {
        return "conversations";
    }

    public Conversation createConversation(long userId, String title, AIMode mode, String providerName, String modelName) throws SQLException {
        String sql = """
                INSERT INTO conversations (user_id, title, ai_mode, provider_name, model_name)
                VALUES (?, ?, ?, ?, ?)
                RETURNING id, user_id, title, ai_mode, provider_name, model_name, summary, is_pinned, is_archived, created_at, updated_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, title);
            ps.setString(3, mode.name());
            ps.setString(4, providerName);
            ps.setString(5, modelName);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapConversation(rs);
            }
        }
    }

    public Optional<Conversation> findById(long conversationId) throws SQLException {
        String sql = "SELECT id, user_id, title, ai_mode, provider_name, model_name, summary, is_pinned, is_archived, created_at, updated_at FROM conversations WHERE id = ?";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, conversationId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapConversation(rs)) : Optional.empty();
            }
        }
    }

    public List<Conversation> listConversations(long userId, int limit) throws SQLException {
        String sql = """
                SELECT id, user_id, title, ai_mode, provider_name, model_name, summary, is_pinned, is_archived, created_at, updated_at
                FROM conversations
                WHERE user_id = ? AND is_archived = FALSE
                ORDER BY is_pinned DESC, updated_at DESC
                LIMIT ?
                """;
        List<Conversation> list = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapConversation(rs));
                }
            }
        }
        return list;
    }

    public List<Conversation> searchConversations(long userId, String query) throws SQLException {
        String sql = """
                SELECT DISTINCT c.id, c.user_id, c.title, c.ai_mode, c.provider_name, c.model_name,
                       c.summary, c.is_pinned, c.is_archived, c.created_at, c.updated_at
                FROM conversations c
                LEFT JOIN messages m ON m.conversation_id = c.id
                WHERE c.user_id = ?
                  AND (LOWER(c.title) LIKE LOWER(?) OR LOWER(m.content) LIKE LOWER(?))
                ORDER BY c.updated_at DESC
                LIMIT 50
                """;
        String like = "%" + (query == null ? "" : query.trim()) + "%";
        List<Conversation> results = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, like);
            ps.setString(3, like);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(mapConversation(rs));
                }
            }
        }
        return results;
    }

    public void updateConversationMetadata(long conversationId, String title, String summary) throws SQLException {
        String sql = "UPDATE conversations SET title = COALESCE(?, title), summary = COALESCE(?, summary) WHERE id = ?";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, title);
            ps.setString(2, summary);
            ps.setLong(3, conversationId);
            ps.executeUpdate();
        }
    }

    public void deleteConversation(long conversationId) throws SQLException {
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM conversations WHERE id = ?")) {
            ps.setLong(1, conversationId);
            ps.executeUpdate();
        }
    }

    public Message addMessage(long conversationId, String role, String content, String providerUsed,
                              String modelUsed, String toolName, String toolInputJson, String toolStatus, long latencyMs) throws SQLException {
        return txManager.inTransaction(conn -> {
            String insertSql = """
                    INSERT INTO messages (conversation_id, role, content, provider_used, model_used, tool_name, tool_input_json, tool_status, latency_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    RETURNING id, conversation_id, role, content, provider_used, model_used, tool_name, tool_input_json, tool_status, latency_ms, created_at
                    """;
            Message created;
            try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                ps.setLong(1, conversationId);
                ps.setString(2, role);
                ps.setString(3, content);
                ps.setString(4, providerUsed);
                ps.setString(5, modelUsed);
                ps.setString(6, toolName);
                ps.setString(7, toolInputJson);
                ps.setString(8, toolStatus);
                ps.setLong(9, Math.max(0, latencyMs));
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    created = mapMessage(rs);
                }
            }
            try (PreparedStatement touch = conn.prepareStatement("UPDATE conversations SET updated_at = CURRENT_TIMESTAMP WHERE id = ?")) {
                touch.setLong(1, conversationId);
                touch.executeUpdate();
            }
            return created;
        });
    }

    public List<Message> listMessages(long conversationId, int limit) throws SQLException {
        if (limit < 1) {
            throw new IllegalArgumentException("Message limit must be positive");
        }
        String sql = """
                SELECT * FROM (
                    SELECT id, conversation_id, role, content, provider_used, model_used, tool_name, tool_input_json, tool_status, latency_ms, created_at
                    FROM messages
                    WHERE conversation_id = ?
                    ORDER BY created_at DESC, id DESC
                    LIMIT ?
                ) recent
                ORDER BY created_at ASC, id ASC
                """;
        List<Message> messages = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, conversationId);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    messages.add(mapMessage(rs));
                }
            }
        }
        return messages;
    }

    public java.util.Map<UUID, Long> findAppliedOperations(List<UUID> operationIds) throws SQLException {
        if (operationIds.isEmpty()) return java.util.Map.of();
        java.util.Map<UUID, Long> results = new java.util.HashMap<>();
        try (Connection conn = pool.getConnection()) {
            java.sql.Array ids = conn.createArrayOf("uuid", operationIds.toArray());
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT operation_id, result_id FROM conversation_sync_operations WHERE operation_id = ANY (?) AND result_id IS NOT NULL")) {
                ps.setArray(1, ids);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) results.put(rs.getObject("operation_id", UUID.class), rs.getLong("result_id"));
                }
            } finally {
                ids.free();
            }
        }
        return results;
    }

    public long replayCreate(UUID operationId, Conversation conversation) throws SQLException {
        return replay(operationId, "CREATE", conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO conversations (user_id, title, ai_mode, provider_name, model_name, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
                    """)) {
                ps.setLong(1, conversation.userId());
                ps.setString(2, conversation.title());
                ps.setString(3, conversation.aiMode().name());
                ps.setString(4, conversation.providerName());
                ps.setString(5, conversation.modelName());
                ps.setObject(6, conversation.createdAt());
                ps.setObject(7, conversation.updatedAt());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new SQLException("Conversation insert returned no ID");
                    return rs.getLong(1);
                }
            }
        });
    }

    public long replayMessage(UUID operationId, long conversationId, Message message) throws SQLException {
        return replay(operationId, "MESSAGE", conn -> {
            long id;
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO messages (conversation_id, role, content, provider_used, model_used, tool_name,
                                          tool_input_json, tool_status, latency_ms, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                    """)) {
                ps.setLong(1, conversationId);
                ps.setString(2, message.role());
                ps.setString(3, message.content());
                ps.setString(4, message.providerUsed());
                ps.setString(5, message.modelUsed());
                ps.setString(6, message.toolName());
                ps.setString(7, message.toolInputJson());
                ps.setString(8, message.toolStatus());
                ps.setLong(9, message.latencyMs());
                ps.setObject(10, message.createdAt());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new SQLException("Message insert returned no ID");
                    id = rs.getLong(1);
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE conversations SET updated_at = GREATEST(updated_at, ?) WHERE id = ?")) {
                ps.setObject(1, message.createdAt());
                ps.setLong(2, conversationId);
                ps.executeUpdate();
            }
            return id;
        });
    }

    public long replayDelete(UUID operationId, long conversationId) throws SQLException {
        return replay(operationId, "DELETE", conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM conversations WHERE id = ?")) {
                ps.setLong(1, conversationId);
                ps.executeUpdate();
            }
            return conversationId;
        });
    }

    public long replayMetadata(UUID operationId, long conversationId, String title, String summary) throws SQLException {
        return replay(operationId, "METADATA", conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE conversations SET title = COALESCE(?, title), summary = COALESCE(?, summary) WHERE id = ?")) {
                ps.setString(1, title);
                ps.setString(2, summary);
                ps.setLong(3, conversationId);
                if (ps.executeUpdate() != 1) throw new SQLException("Conversation no longer exists");
            }
            return conversationId;
        });
    }

    private long replay(UUID operationId, String kind, TransactionManager.SqlCallback<Long> action) throws SQLException {
        return txManager.inTransaction(conn -> {
            // The ledger survives conversation deletion so an uncertain commit cannot resurrect history.
            boolean claimed;
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO conversation_sync_operations (operation_id, operation_kind)
                    VALUES (?, ?) ON CONFLICT (operation_id) DO NOTHING RETURNING operation_id
                    """)) {
                ps.setObject(1, operationId);
                ps.setString(2, kind);
                try (ResultSet rs = ps.executeQuery()) {
                    claimed = rs.next();
                }
            }
            if (!claimed) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT result_id, operation_kind FROM conversation_sync_operations WHERE operation_id = ?")) {
                    ps.setObject(1, operationId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || !kind.equals(rs.getString("operation_kind"))) {
                            throw new SQLException("Invalid conversation sync operation");
                        }
                        long result = rs.getLong("result_id");
                        if (rs.wasNull()) throw new SQLException("Incomplete conversation sync operation");
                        return result;
                    }
                }
            }
            long result = action.execute(conn);
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE conversation_sync_operations SET result_id = ? WHERE operation_id = ?")) {
                ps.setLong(1, result);
                ps.setObject(2, operationId);
                ps.executeUpdate();
            }
            return result;
        });
    }

    private Conversation mapConversation(ResultSet rs) throws SQLException {
        return new Conversation(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("title"),
                AIMode.valueOf(rs.getString("ai_mode")),
                rs.getString("provider_name"),
                rs.getString("model_name"),
                rs.getString("summary"),
                rs.getBoolean("is_pinned"),
                rs.getBoolean("is_archived"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class)
        );
    }

    private Message mapMessage(ResultSet rs) throws SQLException {
        return new Message(
                rs.getLong("id"),
                rs.getLong("conversation_id"),
                rs.getString("role"),
                rs.getString("content"),
                rs.getString("provider_used"),
                rs.getString("model_used"),
                rs.getString("tool_name"),
                rs.getString("tool_input_json"),
                rs.getString("tool_status"),
                rs.getLong("latency_ms"),
                rs.getObject("created_at", OffsetDateTime.class)
        );
    }
}
