package com.jarvis.database;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Executes versioned PostgreSQL SQL migrations idempotently and transactionally.
 */
public class MigrationRunner {

    private static final Logger log = LoggerFactory.getLogger(MigrationRunner.class);

    private static final List<String> MIGRATION_FILES = List.of(
            "V001__initial_schema.sql",
            "V002__seed_defaults.sql",
            "V003__ollama_cloud_provider.sql",
            "V004__conversation_sync.sql"
    );

    private final DatabaseConnectionPool pool;

    public MigrationRunner(DatabaseConnectionPool pool) {
        this.pool = pool;
    }

    public int runMigrations() throws SQLException {
        if (!pool.isConnected()) {
            throw new SQLException("Cannot run migrations: PostgreSQL pool is offline.");
        }
        ensureMigrationsTable();
        int appliedCount = 0;

        for (String fileName : MIGRATION_FILES) {
            String version = fileName.split("__")[0];
            String sql = loadMigrationResource("/db/migrations/" + fileName);
            String checksum = sha256(sql);

            if (isVersionApplied(version, checksum)) {
                continue;
            }

            log.info("Applying PostgreSQL migration {}...", fileName);
            try (Connection conn = pool.getConnection()) {
                boolean origAutoCommit = conn.getAutoCommit();
                conn.setAutoCommit(false);
                try {
                    List<String> statements = splitSqlStatements(sql);
                    try (Statement stmt = conn.createStatement()) {
                        for (String singleSql : statements) {
                            stmt.execute(singleSql);
                        }
                    }
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO schema_migrations (version, filename, checksum) VALUES (?, ?, ?)")) {
                        ps.setString(1, version);
                        ps.setString(2, fileName);
                        ps.setString(3, checksum);
                        ps.executeUpdate();
                    }
                    conn.commit();
                    appliedCount++;
                    log.info("Successfully applied migration {}", fileName);
                } catch (Exception ex) {
                    conn.rollback();
                    throw new SQLException("Migration failed in " + fileName + ": " + ex.getMessage(), ex);
                } finally {
                    conn.setAutoCommit(origAutoCommit);
                }
            }
        }
        return appliedCount;
    }

    private void ensureMigrationsTable() throws SQLException {
        String ddl = """
                CREATE TABLE IF NOT EXISTS schema_migrations (
                    version VARCHAR(32) PRIMARY KEY,
                    filename VARCHAR(255) NOT NULL,
                    checksum VARCHAR(64) NOT NULL,
                    applied_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                );
                """;
        try (Connection conn = pool.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        }
    }

    private boolean isVersionApplied(String version, String expectedChecksum) throws SQLException {
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT checksum FROM schema_migrations WHERE version = ?")) {
            ps.setString(1, version);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                String actual = rs.getString("checksum");
                if (!actual.equals(expectedChecksum)) {
                    log.warn("Checksum mismatch for migration {}: expected {} vs recorded {}", version, expectedChecksum, actual);
                }
                return true;
            }
        }
    }

    /**
     * Splits a PostgreSQL script into executable statements while respecting dollar-quoted blocks ($$...$$),
     * single-quoted strings, and -- single-line comments.
     */
    public static List<String> splitSqlStatements(String script) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingleQuote = false;
        boolean inDollarQuote = false;
        boolean inLineComment = false;

        int len = script.length();
        for (int i = 0; i < len; i++) {
            char c = script.charAt(i);
            char next = (i + 1 < len) ? script.charAt(i + 1) : '\0';

            if (inLineComment) {
                if (c == '\n') {
                    inLineComment = false;
                    current.append(c);
                }
                continue;
            }

            if (!inSingleQuote && !inDollarQuote && c == '-' && next == '-') {
                inLineComment = true;
                i++;
                continue;
            }

            if (!inDollarQuote && c == '\'') {
                current.append(c);
                if (inSingleQuote && next == '\'') {
                    current.append(next);
                    i++;
                } else {
                    inSingleQuote = !inSingleQuote;
                }
                continue;
            }

            if (!inSingleQuote && c == '$' && next == '$') {
                inDollarQuote = !inDollarQuote;
                current.append("$$");
                i++;
                continue;
            }

            if (!inSingleQuote && !inDollarQuote && c == ';') {
                String trimmed = current.toString().trim();
                if (!trimmed.isEmpty()) {
                    statements.add(trimmed);
                }
                current.setLength(0);
                continue;
            }

            current.append(c);
        }

        String tail = current.toString().trim();
        if (!tail.isEmpty()) {
            statements.add(tail);
        }
        return statements;
    }

    private String loadMigrationResource(String path) {
        try (InputStream in = getClass().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Missing SQL migration resource: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed reading migration " + path, e);
        }
    }

    private String sha256(String content) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
