package com.jarvis.util;

import com.jarvis.database.DatabaseConfig;
import com.jarvis.database.DatabaseConnectionPool;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * Utilitas koneksi JDBC PostgreSQL (package util) yang terhubung ke HikariCP DatabaseConnectionPool.
 */
public final class KoneksiDB {

    private static volatile DatabaseConnectionPool activePool;

    private KoneksiDB() {
    }

    public static void attachPool(DatabaseConnectionPool pool) {
        activePool = pool;
    }

    public static Connection getConnection() throws SQLException {
        DatabaseConnectionPool pool = activePool;
        if (pool == null) {
            throw new SQLException("KoneksiDB belum diinisialisasi.");
        }
        return pool.getConnection();
    }

    public static Connection openDirectConnection(DatabaseConfig config) throws SQLException {
        return DriverManager.getConnection(config.jdbcUrl(), config.username(), config.password());
    }

    public static boolean isConnected() {
        DatabaseConnectionPool pool = activePool;
        return pool != null && pool.isConnected();
    }
}
