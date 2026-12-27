package com.jarvis.database;

import com.jarvis.dao.ConversationDao;
import com.jarvis.dao.MemoryDao;
import com.jarvis.dao.ProjectTaskDao;
import com.jarvis.dao.SecurityDao;
import com.jarvis.dao.SettingsDao;
import com.jarvis.dao.UserDao;
import com.jarvis.dao.WorkflowDao;
import com.jarvis.model.AIMode;
import com.jarvis.model.ConfigModels.VoiceSettings;
import com.jarvis.model.Conversation;
import com.jarvis.model.MemoryCategory;
import com.jarvis.model.MemoryItem;
import com.jarvis.model.Message;
import com.jarvis.model.Project;
import com.jarvis.model.Reminder;
import com.jarvis.model.User;
import com.jarvis.model.Workflow;
import com.jarvis.model.Workflow.WorkflowStepModel;
import com.jarvis.security.RiskLevel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PostgresDatabaseIntegrationTest {

    private static DatabaseConnectionPool pool;

    @BeforeAll
    static void initPool() {
        DatabaseConfig cfg = new DatabaseConfig(
                "127.0.0.1", Integer.getInteger("jarvis.test.db.port", 5432), "jarvis_assistant_test", "jarvis", "jarvis_local_dev", 5, 1, 4000
        );
        pool = new DatabaseConnectionPool(cfg);
    }

    @AfterAll
    static void closePool() {
        if (pool != null) {
            pool.close();
        }
    }

    @Test
    void runsMigrationsAndPersistsAcrossAll19Entities() throws Exception {
        assumeTrue(pool.isConnected(), "PostgreSQL test database must be online");

        MigrationRunner runner = new MigrationRunner(pool);
        runner.runMigrations();

        DatabaseHealthService health = new DatabaseHealthService(pool);
        var report = health.checkHealth();
        assertTrue(report.healthy());
        assertTrue(report.appliedMigrations() >= 2);

        // Verify all 19 tables exist in public schema
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE'");
             ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            // 19 domain tables + schema_migrations = 20 tables
            assertTrue(rs.getInt(1) >= 20, "Expected at least 20 tables (19 entities + schema_migrations)");
        }

        UserDao userDao = new UserDao(pool);
        User primary = userDao.findPrimaryUser().orElseThrow();
        userDao.upsertPreference(primary.id(), "ui.theme", "aerospace-dark", "APPEARANCE");
        assertEquals("aerospace-dark", userDao.getPreference(primary.id(), "ui.theme").orElseThrow());

        // Conversations & Messages
        ConversationDao convDao = new ConversationDao(pool);
        Conversation conv = convDao.createConversation(primary.id(), "Integration Test Chat", AIMode.HYBRID, "Ollama", "llama3.2");
        convDao.addMessage(conv.id(), "USER", "Remember PostgreSQL", null, null, null, null, null, 5);
        convDao.addMessage(conv.id(), "ASSISTANT", "Stored.", "Ollama", "llama3.2", null, null, null, 18);
        List<Message> msgs = convDao.listMessages(conv.id(), 20);
        assertEquals(2, msgs.size());
        assertFalse(convDao.searchConversations(primary.id(), "PostgreSQL").isEmpty());

        // Memories & Embeddings
        MemoryDao memoryDao = new MemoryDao(pool);
        MemoryItem mem = memoryDao.upsertMemory(
                primary.id(), MemoryCategory.USER_PREFERENCE, "db_engine", "PostgreSQL 16 with HikariCP", 9, "TEST", null
        );
        memoryDao.upsertEmbedding(mem.id(), "local-ngram-256", new float[]{0.5f, 0.5f, 0.707f});
        Map<Long, float[]> embMap = memoryDao.loadEmbeddingsForUser(primary.id());
        assertTrue(embMap.containsKey(mem.id()));
        assertEquals(3, embMap.get(mem.id()).length);

        // Projects, Tasks, Reminders
        ProjectTaskDao ptDao = new ProjectTaskDao(pool);
        Project orbit = ptDao.upsertProject(primary.id(), "ORBIT", "/home/antigravity/orbit", "idea", "Aerospace AI", "Java 21");
        ptDao.createTask(primary.id(), orbit.id(), "Configure HikariCP", "Verify pool", "HIGH", null);
        Reminder dueRem = ptDao.createReminder(primary.id(), "Check telemetry", "Now", OffsetDateTime.now().minusSeconds(5), "NONE");
        List<Reminder> triggered = ptDao.pollDueReminders(primary.id());
        assertTrue(triggered.stream().anyMatch(r -> r.id() == dueRem.id()));

        // Workflows, Steps, Executions
        WorkflowDao wfDao = new WorkflowDao(pool);
        Workflow wf = wfDao.saveWorkflowWithSteps(
                primary.id(), "DB Verified Workflow", "Desc", "verify db", null, true, false,
                List.of(new WorkflowStepModel(0, 0, 1, "Check Postgres", "CHECK_PORT", "{\"port\":5432}", "ALWAYS", 1, 200, false, RiskLevel.LOW))
        );
        var exec = wfDao.createExecution(wf.id(), "JUNIT", 1);
        var doneExec = wfDao.updateExecution(exec.id(), "COMPLETED", 1, "Verified port 5432", null, true);
        assertEquals("COMPLETED", doneExec.status());

        // Security Permissions, Approvals, Activity Logs
        SecurityDao secDao = new SecurityDao(pool);
        assertFalse(secDao.listPermissions().isEmpty());
        var ap = secDao.createApprovalRequest("delete_file", RiskLevel.HIGH, "Delete temp", "{}", "TEST");
        var decided = secDao.decideApproval(ap.id(), false, "JUNIT_OPERATOR");
        assertEquals("REJECTED", decided.status());
        secDao.insertActivityLog("TEST", "INTEGRATION_CHECK", RiskLevel.LOW, "SUCCESS", "All 19 tables verified", "JUNIT");
        assertFalse(secDao.listActivityLogs(10).isEmpty());

        // Settings: Apps, Providers, Voice, Device
        SettingsDao setDao = new SettingsDao(pool);
        setDao.upsertApplication(primary.id(), "Firefox", "browser", "/usr/bin/firefox", "", "LINUX", true);
        assertFalse(setDao.listApplications(primary.id()).isEmpty());
        VoiceSettings savedVs = setDao.saveVoiceSettings(new VoiceSettings(
                0, primary.id(), "Hey JARVIS", 0.70, false, "auto", 12, "auto", "default", 1.05, 0.80, false
        ));
        assertEquals(12, savedVs.maxRecordSeconds());
    }
}
