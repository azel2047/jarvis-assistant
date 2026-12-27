package com.jarvis.dao;

import com.jarvis.database.DatabaseConnectionPool;
import com.jarvis.model.Project;
import com.jarvis.model.Reminder;
import com.jarvis.model.TaskItem;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class ProjectTaskDao extends BaseDao {

    public ProjectTaskDao(DatabaseConnectionPool pool) {
        super(pool);
    }

    @Override
    public String tableName() {
        return "projects";
    }

    public Project upsertProject(long userId, String name, String rootPath, String ideCommand, String description, String techStack) throws SQLException {
        String sql = """
                INSERT INTO projects (user_id, name, root_path, ide_command, description, tech_stack)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, name)
                DO UPDATE SET root_path = EXCLUDED.root_path,
                              ide_command = EXCLUDED.ide_command,
                              description = EXCLUDED.description,
                              tech_stack = EXCLUDED.tech_stack
                RETURNING id, user_id, name, root_path, ide_command, description, tech_stack, status, created_at, updated_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, name);
            ps.setString(3, rootPath);
            ps.setString(4, ideCommand);
            ps.setString(5, description);
            ps.setString(6, techStack);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapProject(rs);
            }
        }
    }

    public List<Project> listProjects(long userId) throws SQLException {
        String sql = "SELECT id, user_id, name, root_path, ide_command, description, tech_stack, status, created_at, updated_at FROM projects WHERE user_id = ? ORDER BY updated_at DESC";
        List<Project> list = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapProject(rs));
                }
            }
        }
        return list;
    }

    public Optional<Project> findProjectByName(long userId, String nameQuery) throws SQLException {
        String sql = "SELECT id, user_id, name, root_path, ide_command, description, tech_stack, status, created_at, updated_at FROM projects WHERE user_id = ? AND LOWER(name) LIKE LOWER(?) LIMIT 1";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, "%" + nameQuery.trim() + "%");
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapProject(rs)) : Optional.empty();
            }
        }
    }

    public TaskItem createTask(long userId, Long projectId, String title, String description, String priority, OffsetDateTime dueAt) throws SQLException {
        String sql = """
                INSERT INTO tasks (user_id, project_id, title, description, priority, due_at)
                VALUES (?, ?, ?, ?, ?, ?)
                RETURNING id, user_id, project_id, title, description, priority, status, due_at, created_at, updated_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            if (projectId != null) {
                ps.setLong(2, projectId);
            } else {
                ps.setNull(2, Types.BIGINT);
            }
            ps.setString(3, title);
            ps.setString(4, description);
            ps.setString(5, priority == null ? "MEDIUM" : priority);
            if (dueAt != null) {
                ps.setObject(6, dueAt);
            } else {
                ps.setNull(6, Types.TIMESTAMP_WITH_TIMEZONE);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapTask(rs);
            }
        }
    }

    public List<TaskItem> listTasks(long userId) throws SQLException {
        String sql = "SELECT id, user_id, project_id, title, description, priority, status, due_at, created_at, updated_at FROM tasks WHERE user_id = ? ORDER BY created_at DESC";
        List<TaskItem> list = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapTask(rs));
                }
            }
        }
        return list;
    }

    public Reminder createReminder(long userId, String title, String notes, OffsetDateTime remindAt, String recurrence) throws SQLException {
        String sql = """
                INSERT INTO reminders (user_id, title, notes, remind_at, recurrence)
                VALUES (?, ?, ?, ?, ?)
                RETURNING id, user_id, title, notes, remind_at, is_triggered, is_dismissed, recurrence, created_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, title);
            ps.setString(3, notes);
            ps.setObject(4, remindAt);
            ps.setString(5, recurrence == null ? "NONE" : recurrence);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapReminder(rs);
            }
        }
    }

    public List<Reminder> listActiveReminders(long userId) throws SQLException {
        String sql = "SELECT id, user_id, title, notes, remind_at, is_triggered, is_dismissed, recurrence, created_at FROM reminders WHERE user_id = ? AND is_dismissed = FALSE ORDER BY remind_at ASC";
        List<Reminder> list = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapReminder(rs));
                }
            }
        }
        return list;
    }

    public List<Reminder> pollDueReminders(long userId) throws SQLException {
        String sql = """
                UPDATE reminders
                SET is_triggered = TRUE
                WHERE user_id = ? AND is_triggered = FALSE AND is_dismissed = FALSE AND remind_at <= CURRENT_TIMESTAMP
                RETURNING id, user_id, title, notes, remind_at, is_triggered, is_dismissed, recurrence, created_at
                """;
        List<Reminder> due = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    due.add(mapReminder(rs));
                }
            }
        }
        return due;
    }

    public void dismissReminder(long reminderId) throws SQLException {
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE reminders SET is_dismissed = TRUE WHERE id = ?")) {
            ps.setLong(1, reminderId);
            ps.executeUpdate();
        }
    }

    private Project mapProject(ResultSet rs) throws SQLException {
        return new Project(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("name"),
                rs.getString("root_path"),
                rs.getString("ide_command"),
                rs.getString("description"),
                rs.getString("tech_stack"),
                rs.getString("status"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class)
        );
    }

    private TaskItem mapTask(ResultSet rs) throws SQLException {
        long projId = rs.getLong("project_id");
        Long nullableProj = rs.wasNull() ? null : projId;
        return new TaskItem(
                rs.getLong("id"),
                rs.getLong("user_id"),
                nullableProj,
                rs.getString("title"),
                rs.getString("description"),
                rs.getString("priority"),
                rs.getString("status"),
                rs.getObject("due_at", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class)
        );
    }

    private Reminder mapReminder(ResultSet rs) throws SQLException {
        return new Reminder(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("title"),
                rs.getString("notes"),
                rs.getObject("remind_at", OffsetDateTime.class),
                rs.getBoolean("is_triggered"),
                rs.getBoolean("is_dismissed"),
                rs.getString("recurrence"),
                rs.getObject("created_at", OffsetDateTime.class)
        );
    }
}
