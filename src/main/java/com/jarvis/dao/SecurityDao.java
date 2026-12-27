package com.jarvis.dao;

import com.jarvis.database.DatabaseConnectionPool;
import com.jarvis.model.SecurityModels.ActionApproval;
import com.jarvis.model.SecurityModels.ActivityLog;
import com.jarvis.model.SecurityModels.ToolPermission;
import com.jarvis.security.RiskLevel;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class SecurityDao extends BaseDao {

    public SecurityDao(DatabaseConnectionPool pool) {
        super(pool);
    }

    @Override
    public String tableName() {
        return "tool_permissions";
    }

    public List<ToolPermission> listPermissions() throws SQLException {
        String sql = "SELECT id, tool_name, description, risk_level, is_enabled, require_confirmation, updated_at FROM tool_permissions ORDER BY tool_name ASC";
        List<ToolPermission> list = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(mapPermission(rs));
            }
        }
        return list;
    }

    public Optional<ToolPermission> findPermission(String toolName) throws SQLException {
        String sql = "SELECT id, tool_name, description, risk_level, is_enabled, require_confirmation, updated_at FROM tool_permissions WHERE tool_name = ?";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, toolName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapPermission(rs)) : Optional.empty();
            }
        }
    }

    public ToolPermission upsertPermission(String toolName, String description, RiskLevel riskLevel, boolean enabled, boolean requireConfirmation) throws SQLException {
        // High-risk actions MUST always require confirmation regardless of UI toggle
        boolean enforcedConfirmation = riskLevel == RiskLevel.HIGH || requireConfirmation;
        String sql = """
                INSERT INTO tool_permissions (tool_name, description, risk_level, is_enabled, require_confirmation)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (tool_name)
                DO UPDATE SET description = EXCLUDED.description,
                              risk_level = EXCLUDED.risk_level,
                              is_enabled = EXCLUDED.is_enabled,
                              require_confirmation = EXCLUDED.require_confirmation
                RETURNING id, tool_name, description, risk_level, is_enabled, require_confirmation, updated_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, toolName);
            ps.setString(2, description);
            ps.setString(3, riskLevel.name());
            ps.setBoolean(4, enabled);
            ps.setBoolean(5, enforcedConfirmation);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapPermission(rs);
            }
        }
    }

    public ActionApproval createApprovalRequest(String toolName, RiskLevel riskLevel, String summary, String redactedParams, String requestedBy) throws SQLException {
        String sql = """
                INSERT INTO action_approvals (tool_name, risk_level, action_summary, parameters_redacted, status, requested_by)
                VALUES (?, ?, ?, ?, 'PENDING', ?)
                RETURNING id, tool_name, risk_level, action_summary, parameters_redacted, status, requested_by, decided_by, decided_at, created_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, toolName);
            ps.setString(2, riskLevel.name());
            ps.setString(3, summary);
            ps.setString(4, redactedParams);
            ps.setString(5, requestedBy == null ? "AI_CORE" : requestedBy);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapApproval(rs);
            }
        }
    }

    public ActionApproval decideApproval(long approvalId, boolean approved, String decidedBy) throws SQLException {
        String sql = """
                UPDATE action_approvals
                SET status = ?, decided_by = ?, decided_at = CURRENT_TIMESTAMP
                WHERE id = ?
                RETURNING id, tool_name, risk_level, action_summary, parameters_redacted, status, requested_by, decided_by, decided_at, created_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, approved ? "APPROVED" : "REJECTED");
            ps.setString(2, decidedBy == null ? "OPERATOR" : decidedBy);
            ps.setLong(3, approvalId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapApproval(rs);
                }
                throw new SQLException("Approval ID not found: " + approvalId);
            }
        }
    }

    public List<ActionApproval> listApprovals(String statusFilter, int limit) throws SQLException {
        String sql = statusFilter == null
                ? "SELECT id, tool_name, risk_level, action_summary, parameters_redacted, status, requested_by, decided_by, decided_at, created_at FROM action_approvals ORDER BY created_at DESC LIMIT ?"
                : "SELECT id, tool_name, risk_level, action_summary, parameters_redacted, status, requested_by, decided_by, decided_at, created_at FROM action_approvals WHERE status = ? ORDER BY created_at DESC LIMIT ?";
        List<ActionApproval> list = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (statusFilter == null) {
                ps.setInt(1, limit);
            } else {
                ps.setString(1, statusFilter);
                ps.setInt(2, limit);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapApproval(rs));
                }
            }
        }
        return list;
    }

    public ActivityLog insertActivityLog(String category, String action, RiskLevel riskLevel, String outcome, String detailsRedacted, String actor) throws SQLException {
        String sql = """
                INSERT INTO system_activity_logs (event_category, event_action, risk_level, outcome, details_redacted, actor)
                VALUES (?, ?, ?, ?, ?, ?)
                RETURNING id, event_category, event_action, risk_level, outcome, details_redacted, actor, created_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, category);
            ps.setString(2, action);
            ps.setString(3, riskLevel == null ? RiskLevel.LOW.name() : riskLevel.name());
            ps.setString(4, outcome);
            ps.setString(5, detailsRedacted == null ? "" : detailsRedacted);
            ps.setString(6, actor == null ? "SYSTEM" : actor);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapLog(rs);
            }
        }
    }

    public List<ActivityLog> listActivityLogs(int limit) throws SQLException {
        String sql = "SELECT id, event_category, event_action, risk_level, outcome, details_redacted, actor, created_at FROM system_activity_logs ORDER BY created_at DESC LIMIT ?";
        List<ActivityLog> list = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapLog(rs));
                }
            }
        }
        return list;
    }

    private ToolPermission mapPermission(ResultSet rs) throws SQLException {
        return new ToolPermission(
                rs.getLong("id"),
                rs.getString("tool_name"),
                rs.getString("description"),
                RiskLevel.valueOf(rs.getString("risk_level")),
                rs.getBoolean("is_enabled"),
                rs.getBoolean("require_confirmation"),
                rs.getObject("updated_at", OffsetDateTime.class)
        );
    }

    private ActionApproval mapApproval(ResultSet rs) throws SQLException {
        return new ActionApproval(
                rs.getLong("id"),
                rs.getString("tool_name"),
                RiskLevel.valueOf(rs.getString("risk_level")),
                rs.getString("action_summary"),
                rs.getString("parameters_redacted"),
                rs.getString("status"),
                rs.getString("requested_by"),
                rs.getString("decided_by"),
                rs.getObject("decided_at", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class)
        );
    }

    private ActivityLog mapLog(ResultSet rs) throws SQLException {
        return new ActivityLog(
                rs.getLong("id"),
                rs.getString("event_category"),
                rs.getString("event_action"),
                RiskLevel.valueOf(rs.getString("risk_level")),
                rs.getString("outcome"),
                rs.getString("details_redacted"),
                rs.getString("actor"),
                rs.getObject("created_at", OffsetDateTime.class)
        );
    }
}
