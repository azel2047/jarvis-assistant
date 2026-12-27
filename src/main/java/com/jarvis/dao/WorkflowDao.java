package com.jarvis.dao;

import com.jarvis.database.DatabaseConnectionPool;
import com.jarvis.database.TransactionManager;
import com.jarvis.model.Workflow;
import com.jarvis.model.Workflow.WorkflowExecution;
import com.jarvis.model.Workflow.WorkflowStepModel;
import com.jarvis.security.RiskLevel;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class WorkflowDao extends BaseDao {

    private final TransactionManager txManager;

    public WorkflowDao(DatabaseConnectionPool pool) {
        super(pool);
        this.txManager = new TransactionManager(pool);
    }

    @Override
    public String tableName() {
        return "automation_workflows";
    }

    public Workflow saveWorkflowWithSteps(long userId, String name, String description, String triggerPhrase,
                                          String scheduleCron, boolean enabled, boolean requiresApproval,
                                          List<WorkflowStepModel> steps) throws SQLException {
        return txManager.inTransaction(conn -> {
            String wfSql = """
                    INSERT INTO automation_workflows (user_id, name, description, trigger_phrase, schedule_cron, is_enabled, requires_approval)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (user_id, name)
                    DO UPDATE SET description = EXCLUDED.description,
                                  trigger_phrase = EXCLUDED.trigger_phrase,
                                  schedule_cron = EXCLUDED.schedule_cron,
                                  is_enabled = EXCLUDED.is_enabled,
                                  requires_approval = EXCLUDED.requires_approval
                    RETURNING id, user_id, name, description, trigger_phrase, schedule_cron, is_enabled, requires_approval, created_at, updated_at
                    """;
            long wfId;
            OffsetDateTime createdAt;
            OffsetDateTime updatedAt;
            try (PreparedStatement ps = conn.prepareStatement(wfSql)) {
                ps.setLong(1, userId);
                ps.setString(2, name);
                ps.setString(3, description);
                ps.setString(4, triggerPhrase);
                ps.setString(5, scheduleCron);
                ps.setBoolean(6, enabled);
                ps.setBoolean(7, requiresApproval);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    wfId = rs.getLong("id");
                    createdAt = rs.getObject("created_at", OffsetDateTime.class);
                    updatedAt = rs.getObject("updated_at", OffsetDateTime.class);
                }
            }

            try (PreparedStatement del = conn.prepareStatement("DELETE FROM workflow_steps WHERE workflow_id = ?")) {
                del.setLong(1, wfId);
                del.executeUpdate();
            }

            List<WorkflowStepModel> savedSteps = new ArrayList<>();
            if (steps != null) {
                String stepSql = """
                        INSERT INTO workflow_steps (workflow_id, step_order, step_name, action_type, parameters_json, condition_expr, max_retries, retry_delay_ms, requires_approval, risk_level)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        RETURNING id, workflow_id, step_order, step_name, action_type, parameters_json, condition_expr, max_retries, retry_delay_ms, requires_approval, risk_level
                        """;
                int order = 1;
                for (WorkflowStepModel s : steps) {
                    try (PreparedStatement ps = conn.prepareStatement(stepSql)) {
                        ps.setLong(1, wfId);
                        ps.setInt(2, order++);
                        ps.setString(3, s.stepName());
                        ps.setString(4, s.actionType());
                        ps.setString(5, s.parametersJson() == null ? "{}" : s.parametersJson());
                        ps.setString(6, s.conditionExpr() == null ? "ALWAYS" : s.conditionExpr());
                        ps.setInt(7, Math.max(0, s.maxRetries()));
                        ps.setInt(8, Math.max(0, s.retryDelayMs()));
                        ps.setBoolean(9, s.requiresApproval());
                        ps.setString(10, s.riskLevel() == null ? RiskLevel.LOW.name() : s.riskLevel().name());
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            savedSteps.add(mapStep(rs));
                        }
                    }
                }
            }

            return new Workflow(wfId, userId, name, description, triggerPhrase, scheduleCron, enabled, requiresApproval, savedSteps, createdAt, updatedAt);
        });
    }

    public List<Workflow> listWorkflows(long userId) throws SQLException {
        String sql = "SELECT id, user_id, name, description, trigger_phrase, schedule_cron, is_enabled, requires_approval, created_at, updated_at FROM automation_workflows WHERE user_id = ? ORDER BY name ASC";
        List<Workflow> workflows = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long wfId = rs.getLong("id");
                    List<WorkflowStepModel> steps = loadSteps(conn, wfId);
                    workflows.add(new Workflow(
                            wfId,
                            rs.getLong("user_id"),
                            rs.getString("name"),
                            rs.getString("description"),
                            rs.getString("trigger_phrase"),
                            rs.getString("schedule_cron"),
                            rs.getBoolean("is_enabled"),
                            rs.getBoolean("requires_approval"),
                            steps,
                            rs.getObject("created_at", OffsetDateTime.class),
                            rs.getObject("updated_at", OffsetDateTime.class)
                    ));
                }
            }
        }
        return workflows;
    }

    public Optional<Workflow> findById(long workflowId) throws SQLException {
        String sql = "SELECT id, user_id, name, description, trigger_phrase, schedule_cron, is_enabled, requires_approval, created_at, updated_at FROM automation_workflows WHERE id = ?";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, workflowId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                List<WorkflowStepModel> steps = loadSteps(conn, workflowId);
                return Optional.of(new Workflow(
                        rs.getLong("id"),
                        rs.getLong("user_id"),
                        rs.getString("name"),
                        rs.getString("description"),
                        rs.getString("trigger_phrase"),
                        rs.getString("schedule_cron"),
                        rs.getBoolean("is_enabled"),
                        rs.getBoolean("requires_approval"),
                        steps,
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("updated_at", OffsetDateTime.class)
                ));
            }
        }
    }

    public void deleteWorkflow(long workflowId) throws SQLException {
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM automation_workflows WHERE id = ?")) {
            ps.setLong(1, workflowId);
            ps.executeUpdate();
        }
    }

    public WorkflowExecution createExecution(long workflowId, String triggeredBy, int totalSteps) throws SQLException {
        String sql = """
                INSERT INTO workflow_executions (workflow_id, triggered_by, status, steps_completed, total_steps, execution_log)
                VALUES (?, ?, 'RUNNING', 0, ?, '')
                RETURNING id, workflow_id, triggered_by, status, steps_completed, total_steps, execution_log, error_message, started_at, finished_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, workflowId);
            ps.setString(2, triggeredBy);
            ps.setInt(3, totalSteps);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapExecution(rs);
            }
        }
    }

    public WorkflowExecution updateExecution(long executionId, String status, int stepsCompleted, String logText, String errorMessage, boolean finished) throws SQLException {
        String sql = finished
                ? "UPDATE workflow_executions SET status = ?, steps_completed = ?, execution_log = ?, error_message = ?, finished_at = CURRENT_TIMESTAMP WHERE id = ? RETURNING id, workflow_id, triggered_by, status, steps_completed, total_steps, execution_log, error_message, started_at, finished_at"
                : "UPDATE workflow_executions SET status = ?, steps_completed = ?, execution_log = ?, error_message = ? WHERE id = ? RETURNING id, workflow_id, triggered_by, status, steps_completed, total_steps, execution_log, error_message, started_at, finished_at";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status);
            ps.setInt(2, stepsCompleted);
            ps.setString(3, logText == null ? "" : logText);
            ps.setString(4, errorMessage);
            ps.setLong(5, executionId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapExecution(rs);
            }
        }
    }

    public List<WorkflowExecution> listExecutions(int limit) throws SQLException {
        String sql = "SELECT id, workflow_id, triggered_by, status, steps_completed, total_steps, execution_log, error_message, started_at, finished_at FROM workflow_executions ORDER BY started_at DESC LIMIT ?";
        List<WorkflowExecution> list = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapExecution(rs));
                }
            }
        }
        return list;
    }

    private List<WorkflowStepModel> loadSteps(Connection conn, long workflowId) throws SQLException {
        String sql = "SELECT id, workflow_id, step_order, step_name, action_type, parameters_json, condition_expr, max_retries, retry_delay_ms, requires_approval, risk_level FROM workflow_steps WHERE workflow_id = ? ORDER BY step_order ASC";
        List<WorkflowStepModel> steps = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, workflowId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    steps.add(mapStep(rs));
                }
            }
        }
        return steps;
    }

    private WorkflowStepModel mapStep(ResultSet rs) throws SQLException {
        return new WorkflowStepModel(
                rs.getLong("id"),
                rs.getLong("workflow_id"),
                rs.getInt("step_order"),
                rs.getString("step_name"),
                rs.getString("action_type"),
                rs.getString("parameters_json"),
                rs.getString("condition_expr"),
                rs.getInt("max_retries"),
                rs.getInt("retry_delay_ms"),
                rs.getBoolean("requires_approval"),
                RiskLevel.valueOf(rs.getString("risk_level"))
        );
    }

    private WorkflowExecution mapExecution(ResultSet rs) throws SQLException {
        return new WorkflowExecution(
                rs.getLong("id"),
                rs.getLong("workflow_id"),
                rs.getString("triggered_by"),
                rs.getString("status"),
                rs.getInt("steps_completed"),
                rs.getInt("total_steps"),
                rs.getString("execution_log"),
                rs.getString("error_message"),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class)
        );
    }
}
