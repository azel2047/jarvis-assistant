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

public class ConversationDao {

    private final DatabaseConnectionPool pool;
    private final TransactionManager txManager;

    public ConversationDao(DatabaseConnectionPool pool) {
        this.pool = pool;
        this.txManager = new TransactionManager(pool);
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
        String sql = """
                SELECT id, conversation_id, role, content, provider_used, model_used, tool_name, tool_input_json, tool_status, latency_ms, created_at
                FROM messages
                WHERE conversation_id = ?
                ORDER BY created_at ASC, id ASC
                LIMIT ?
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
