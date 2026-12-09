package com.jarvis.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

public class DatabaseHealthService {

    public record HealthReport(
            boolean healthy,
            String serverVersion,
            long latencyMs,
            int appliedMigrations,
            String statusMessage,
            String recoveryInstructions
    ) {
    }

    private final DatabaseConnectionPool pool;

    public DatabaseHealthService(DatabaseConnectionPool pool) {
        this.pool = pool;
    }

    public HealthReport checkHealth() {
        long start = System.nanoTime();
        if (!pool.isConnected()) {
            return new HealthReport(
                    false,
                    "OFFLINE",
                    0,
                    0,
                    "PostgreSQL unavailable at " + pool.config().jdbcUrl() + ": " + pool.lastErrorMessage(),
                    buildRecoveryInstructions()
            );
        }

        try (Connection conn = pool.getConnection()) {
            String version = "PostgreSQL";
            int migrations = 0;

            try (PreparedStatement ps = conn.prepareStatement("SHOW server_version");
                 ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    version = "PostgreSQL " + rs.getString(1);
                }
            }

            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM schema_migrations");
                 ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    migrations = rs.getInt(1);
                }
            }

            long latencyMs = (System.nanoTime() - start) / 1_000_000L;
            return new HealthReport(
                    true,
                    version,
                    latencyMs,
                    migrations,
                    "Connected to " + pool.config().databaseName() + " (" + latencyMs + " ms)",
                    ""
            );
        } catch (SQLException e) {
            return new HealthReport(
                    false,
                    "ERROR",
                    0,
                    0,
                    "Database check failed: " + e.getMessage(),
                    buildRecoveryInstructions()
            );
        }
    }

    private String buildRecoveryInstructions() {
        return """
                PostgreSQL Recovery Steps:
                1. Verify PostgreSQL service is running on %s:%d.
                2. Ensure database '%s' exists (run scripts/database/setup_postgres.sh or setup_postgres.ps1).
                3. Check credentials in Settings -> Database Connection or environment variables JARVIS_DB_USER / JARVIS_DB_PASSWORD.
                4. Click 'Reconnect & Migrate' in Settings once PostgreSQL is online.
                """.formatted(pool.config().host(), pool.config().port(), pool.config().databaseName());
    }
}
