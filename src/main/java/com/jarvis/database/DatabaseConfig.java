package com.jarvis.database;

import com.jarvis.config.SecureConfigurationService;

public record DatabaseConfig(
        String host,
        int port,
        String databaseName,
        String username,
        String password,
        int maxPoolSize,
        int minIdle,
        long connectionTimeoutMs
) {
    public static DatabaseConfig fromConfig(SecureConfigurationService config) {
        String envPass = System.getenv("JARVIS_DB_PASSWORD");
        String resolvedPass = (envPass != null && !envPass.isBlank())
                ? envPass
                : config.secretManager().resolveSecret("JARVIS_DB_PASSWORD")
                        .orElseGet(() -> config.getString("jarvis.db.password", "jarvis_local_dev"));

        return new DatabaseConfig(
                config.getString("jarvis.db.host", "127.0.0.1"),
                config.getInt("jarvis.db.port", 5432),
                config.getString("jarvis.db.name", "jarvis_assistant"),
                config.getString("jarvis.db.user", "jarvis"),
                resolvedPass,
                config.getInt("jarvis.db.pool.maxSize", 10),
                config.getInt("jarvis.db.pool.minIdle", 2),
                config.getInt("jarvis.db.pool.connectionTimeoutMs", 5000)
        );
    }

    public String jdbcUrl() {
        return String.format("jdbc:postgresql://%s:%d/%s", host, port, databaseName);
    }
}
