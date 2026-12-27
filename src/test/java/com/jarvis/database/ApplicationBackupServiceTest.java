package com.jarvis.database;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jarvis.util.JsonUtil;
import com.jarvis.util.RuntimePaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ApplicationBackupServiceTest {
    @TempDir Path directory;
    private static final String NOW = "2026-01-01T00:00:00Z";

    private ObjectNode archive() {
        ObjectNode archive = JsonUtil.mapper().createObjectNode();
        archive.put("format", "jarvis-application-backup");
        archive.put("version", 1);
        archive.put("exportedAt", NOW);
        ObjectNode tables = archive.putObject("tables");
        for (String table : List.of("conversations", "messages", "memories", "projects", "tasks", "reminders",
                "automation_workflows", "workflow_steps", "user_preferences", "voice_settings", "device_settings")) {
            tables.putArray(table);
        }
        return archive;
    }

    private ObjectNode add(ObjectNode archive, String table, String json) throws Exception {
        ObjectNode row = (ObjectNode) JsonUtil.readTree(json);
        if (!table.equals("user_preferences")) row.put("created_at", NOW).put("updated_at", NOW);
        ((com.fasterxml.jackson.databind.node.ArrayNode) archive.path("tables").path(table)).add(row);
        return row;
    }

    private ObjectNode conversation(ObjectNode archive) throws Exception {
        return add(archive, "conversations", """
                {"id":7,"title":"Chat","ai_mode":"LOCAL","provider_name":null,"model_name":null,
                 "summary":null,"is_pinned":false,"is_archived":false}
                """);
    }

    private Path save(ObjectNode archive) throws IOException {
        Path path = directory.resolve("backup.json");
        Files.writeString(path, JsonUtil.toJson(archive));
        return path;
    }

    @Test void validatesStrictSchemaAndRejectsLegacyVersionSecretFieldsAndDanglingIds() throws Exception {
        ObjectNode valid = archive();
        ApplicationBackupService.validate(valid);
        assertThrows(IOException.class, () -> ApplicationBackupService.validate(JsonUtil.readTree("{\"memories\":[]}")));
        ObjectNode version = valid.deepCopy();
        version.put("version", 2);
        assertThrows(IOException.class, () -> ApplicationBackupService.validate(version));
        ObjectNode secret = valid.deepCopy();
        ((ObjectNode) secret.path("tables")).putArray("ai_provider_configs");
        assertThrows(IOException.class, () -> ApplicationBackupService.validate(secret));
        ObjectNode unknownColumn = valid.deepCopy();
        conversation(unknownColumn).put("user_id", 99);
        assertThrows(IOException.class, () -> ApplicationBackupService.validate(unknownColumn));
        ObjectNode dangling = valid.deepCopy();
        add(dangling, "messages", """
                {"id":9,"conversation_id":7,"role":"USER","content":"test","provider_used":null,
                 "model_used":null,"tool_name":null,"tool_status":null,"latency_ms":0}
                """);
        assertThrows(IOException.class, () -> ApplicationBackupService.validate(dangling));
        conversation(dangling);
        ApplicationBackupService.validate(dangling);
        conversation(dangling);
        assertThrows(IOException.class, () -> ApplicationBackupService.validate(dangling));
        ObjectNode preference = valid.deepCopy();
        add(preference, "user_preferences", """
                {"id":1,"pref_key":"api.key","pref_value":"dummy","category":"GENERAL"}
                """);
        assertThrows(IOException.class, () -> ApplicationBackupService.validate(preference));
    }

    @Test void offlineExportKeepsExistingFileAndNeverFallsBackToMemory() throws Exception {
        DatabaseConnectionPool pool = mock(DatabaseConnectionPool.class);
        when(pool.getConnection()).thenThrow(new SQLException("offline"));
        Path target = directory.resolve("backup.json");
        Files.writeString(target, "existing archive");
        assertThrows(SQLException.class, () -> new ApplicationBackupService(pool, 1).exportBackup(target));
        assertEquals("existing archive", Files.readString(target));
    }

    @Test void exportsWhitelistedUserSnapshotAndRedactsKnownSecrets() throws Exception {
        DatabaseConnectionPool pool = mock(DatabaseConnectionPool.class);
        Connection connection = mock(Connection.class);
        when(pool.getConnection()).thenReturn(connection);
        List<String> queries = new ArrayList<>();
        List<PreparedStatement> statements = new ArrayList<>();
        when(connection.prepareStatement(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            queries.add(sql);
            PreparedStatement statement = mock(PreparedStatement.class);
            statements.add(statement);
            ResultSet result = mock(ResultSet.class);
            when(statement.executeQuery()).thenReturn(result);
            if (sql.contains(" FROM memories ")) {
                when(result.next()).thenReturn(true, false);
                when(result.getLong("id")).thenReturn(1L);
                when(result.getObject("category")).thenReturn("USER_NOTE");
                when(result.getObject("memory_key")).thenReturn("note");
                when(result.getObject("content")).thenReturn("known-secret password=example");
                when(result.getObject("importance")).thenReturn(5);
                when(result.getObject("source")).thenReturn("TEST");
                for (String field : List.of("created_at", "updated_at")) {
                    when(result.getObject(field)).thenReturn(java.time.OffsetDateTime.parse(NOW));
                    when(result.getObject(field, java.time.OffsetDateTime.class)).thenReturn(java.time.OffsetDateTime.parse(NOW));
                }
            }
            return statement;
        });
        Path target = directory.resolve("backup.json");
        new ApplicationBackupService(pool, 23).exportBackup(target, text -> text.replace("known-secret", "[REDACTED]"));
        String text = Files.readString(target);
        assertFalse(text.contains("known-secret"));
        assertFalse(text.contains("password=example"));
        assertTrue(queries.stream().noneMatch(sql -> sql.contains("SELECT *") || sql.contains("ai_provider_configs") || sql.contains("tool_input_json")));
        for (PreparedStatement statement : statements) verify(statement).setLong(1, 23);
        verify(connection).setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        verify(connection).commit();
        ApplicationBackupService.validate(JsonUtil.readTree(text));
    }

    @Test void importRemapsIdsCopiesUniqueKeysAndKeepsExistingSettings() throws Exception {
        ObjectNode archive = archive();
        conversation(archive);
        add(archive, "messages", """
                {"id":9,"conversation_id":7,"role":"USER","content":"test","provider_used":null,
                 "model_used":null,"tool_name":null,"tool_status":null,"latency_ms":0}
                """);
        add(archive, "memories", """
                {"id":4,"category":"USER_NOTE","memory_key":"existing","content":"note",
                 "importance":5,"source":"TEST","expires_at":null}
                """);
        add(archive, "user_preferences", """
                {"id":1,"pref_key":"ui.theme","pref_value":"dark","category":"APPEARANCE"}
                """);
        DatabaseConnectionPool pool = mock(DatabaseConnectionPool.class);
        Connection connection = mock(Connection.class);
        when(pool.getConnection()).thenReturn(connection);
        List<PreparedStatement> statements = new ArrayList<>();
        when(connection.prepareStatement(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            assertFalse(sql.contains("DELETE"));
            PreparedStatement statement = mock(PreparedStatement.class);
            statements.add(statement);
            ResultSet result = mock(ResultSet.class);
            when(statement.executeQuery()).thenReturn(result);
            when(result.next()).thenReturn(!sql.contains("user_preferences"), false);
            when(result.getLong(1)).thenReturn(100L + statements.size());
            if (sql.contains("user_preferences")) assertTrue(sql.contains("ON CONFLICT (user_id,pref_key) DO NOTHING"));
            return statement;
        });
        var result = new ApplicationBackupService(pool, 42).importBackup(save(archive));
        assertEquals(3, result.insertedRows());
        assertEquals(1, result.skippedSettings());
        verify(statements.get(0)).setLong(1, 42L);
        verify(statements.get(1)).setLong(1, 101L);
        verify(statements.get(2)).setString(eq(3), matches("existing \\[restore .+"));
        verify(connection).commit();
        verify(connection, never()).rollback();
    }

    @Test void importRollsBackAllRowsOnSqlFailure() throws Exception {
        ObjectNode archive = archive();
        conversation(archive);
        DatabaseConnectionPool pool = mock(DatabaseConnectionPool.class);
        Connection connection = mock(Connection.class);
        when(pool.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenThrow(new SQLException("constraint failure"));
        assertThrows(SQLException.class, () -> new ApplicationBackupService(pool, 1).importBackup(save(archive)));
        verify(connection).rollback();
        verify(connection, never()).commit();
    }

    @Test void malformedInputIsRejectedBeforeOpeningDatabase() throws Exception {
        DatabaseConnectionPool pool = mock(DatabaseConnectionPool.class);
        Path path = directory.resolve("invalid.json");
        Files.writeString(path, "{\"version\":1,\"version\":2}");
        assertThrows(IOException.class, () -> new ApplicationBackupService(pool, 1).importBackup(path));
        verifyNoInteractions(pool);
    }

    @Test void bundledResourceResolutionDoesNotUseWorkingDirectory() {
        Path script = RuntimePaths.resource(Path.of("voice-engine/jarvis_voice_daemon.py"));
        assertTrue(script.isAbsolute());
        assertTrue(Files.isRegularFile(script));
        Path absolute = directory.resolve("custom.py");
        assertEquals(absolute, RuntimePaths.resource(absolute));
    }
}
