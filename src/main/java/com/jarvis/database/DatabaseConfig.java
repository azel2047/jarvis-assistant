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

        String host = envOrConfig("JARVIS_DB_HOST", config.getString("jarvis.db.host", "127.0.0.1"));
        int port = parseIntOrDefault(System.getenv("JARVIS_DB_PORT"), config.getInt("jarvis.db.port", 5432));
        String dbName = envOrConfig("JARVIS_DB_NAME", config.getString("jarvis.db.name", "jarvis_assistant"));
        String user = envOrConfig("JARVIS_DB_USER", config.getString("jarvis.db.user", "jarvis"));

        // Also support standard JDBC URL override: jdbc:postgresql://host:port/dbname
        String envUrl = System.getenv("JARVIS_DB_URL");
        if (envUrl != null && envUrl.startsWith("jdbc:postgresql://")) {
            try {
                java.net.URI uri = java.net.URI.create(envUrl.substring("jdbc:".length()));
                if (uri.getHost() != null && !uri.getHost().isBlank()) {
                    host = uri.getHost();
                }
                if (uri.getPort() > 0) {
                    port = uri.getPort();
                }
                if (uri.getPath() != null && uri.getPath().length() > 1) {
                    dbName = uri.getPath().substring(1);
                }
            } catch (Exception ignored) {
            }
        }

        return new DatabaseConfig(
                host,
                port,
                dbName,
                user,
                resolvedPass,
                config.getInt("jarvis.db.pool.maxSize", 10),
                config.getInt("jarvis.db.pool.minIdle", 2),
                config.getInt("jarvis.db.pool.connectionTimeoutMs", 5000)
        );
    }

    private static String envOrConfig(String envName, String fallback) {
        String v = System.getenv(envName);
        return (v != null && !v.isBlank()) ? v.trim() : fallback;
    }

    private static int parseIntOrDefault(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public String jdbcUrl() {
        return String.format("jdbc:postgresql://%s:%d/%s", host, port, databaseName);
    }
}
