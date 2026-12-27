package com.jarvis.dao;

import com.jarvis.database.DatabaseConnectionPool;
import com.jarvis.model.User;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

public class UserDao extends BaseDao {

    public UserDao(DatabaseConnectionPool pool) {
        super(pool);
    }

    @Override
    public String tableName() {
        return "users";
    }

    public Optional<User> findPrimaryUser() throws SQLException {
        String sql = "SELECT id, username, display_name, preferred_language, timezone, personality_profile, is_active, created_at, updated_at FROM users ORDER BY id ASC LIMIT 1";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return Optional.of(mapUser(rs));
            }
            return Optional.empty();
        }
    }

    public User updateUserProfile(long userId, String displayName, String preferredLanguage, String timezone, String personality) throws SQLException {
        String sql = """
                UPDATE users
                SET display_name = ?, preferred_language = ?, timezone = ?, personality_profile = ?
                WHERE id = ?
                RETURNING id, username, display_name, preferred_language, timezone, personality_profile, is_active, created_at, updated_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, displayName);
            ps.setString(2, preferredLanguage);
            ps.setString(3, timezone);
            ps.setString(4, personality);
            ps.setLong(5, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapUser(rs);
                }
                throw new SQLException("User id not found: " + userId);
            }
        }
    }

    public void upsertPreference(long userId, String key, String value, String category) throws SQLException {
        String sql = """
                INSERT INTO user_preferences (user_id, pref_key, pref_value, category)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (user_id, pref_key)
                DO UPDATE SET pref_value = EXCLUDED.pref_value, category = EXCLUDED.category
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, key);
            ps.setString(3, value);
            ps.setString(4, category == null ? "GENERAL" : category);
            ps.executeUpdate();
        }
    }

    public Optional<String> getPreference(long userId, String key) throws SQLException {
        String sql = "SELECT pref_value FROM user_preferences WHERE user_id = ? AND pref_key = ?";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        }
    }

    public Map<String, String> listPreferences(long userId) throws SQLException {
        String sql = "SELECT pref_key, pref_value FROM user_preferences WHERE user_id = ? ORDER BY pref_key";
        Map<String, String> map = new LinkedHashMap<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        return map;
    }

    private User mapUser(ResultSet rs) throws SQLException {
        return new User(
                rs.getLong("id"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("preferred_language"),
                rs.getString("timezone"),
                rs.getString("personality_profile"),
                rs.getBoolean("is_active"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class)
        );
    }
}
