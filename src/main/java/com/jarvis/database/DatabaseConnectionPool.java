package com.jarvis.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Manages the HikariCP PostgreSQL connection pool with graceful degradation if PostgreSQL is unreachable.
 */
public class DatabaseConnectionPool implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(DatabaseConnectionPool.class);

    private DatabaseConfig config;
    private volatile HikariDataSource dataSource;
    private volatile String lastErrorMessage = "";

    public DatabaseConnectionPool(DatabaseConfig config) {
        this.config = config;
        initializePool();
    }

    public synchronized boolean initializePool() {
        close();
        try {
            HikariConfig hikari = new HikariConfig();
            hikari.setJdbcUrl(config.jdbcUrl());
            hikari.setUsername(config.username());
            hikari.setPassword(config.password());
            hikari.setDriverClassName("org.postgresql.Driver");
            hikari.setMaximumPoolSize(config.maxPoolSize());
            hikari.setMinimumIdle(config.minIdle());
            hikari.setConnectionTimeout(config.connectionTimeoutMs());
            hikari.setInitializationFailTimeout(config.connectionTimeoutMs());
            hikari.setPoolName("JarvisPostgresPool");
            hikari.addDataSourceProperty("ApplicationName", "J.A.R.V.I.S Desktop Assistant");

            this.dataSource = new HikariDataSource(hikari);
            this.lastErrorMessage = "";
            log.info("Connected HikariCP pool to PostgreSQL at {}", config.jdbcUrl());
            return true;
        } catch (Exception e) {
            this.dataSource = null;
            this.lastErrorMessage = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            log.warn("PostgreSQL unavailable at {}: {}", config.jdbcUrl(), this.lastErrorMessage);
            return false;
        }
    }

    public synchronized boolean reconfigure(DatabaseConfig newConfig) {
        this.config = newConfig;
        return initializePool();
    }

    public Connection getConnection() throws SQLException {
        HikariDataSource ds = this.dataSource;
        if (ds == null || ds.isClosed()) {
            throw new SQLException("PostgreSQL connection pool is offline (" + lastErrorMessage + ")");
        }
        return ds.getConnection();
    }

    public boolean isConnected() {
        HikariDataSource ds = this.dataSource;
        if (ds == null || ds.isClosed()) {
            return false;
        }
        try (Connection conn = ds.getConnection()) {
            return conn.isValid(2);
        } catch (SQLException e) {
            this.lastErrorMessage = e.getMessage();
            return false;
        }
    }

    public DataSource dataSource() {
        return dataSource;
    }

    public DatabaseConfig config() {
        return config;
    }

    public String lastErrorMessage() {
        return lastErrorMessage;
    }

    @Override
    public synchronized void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
            dataSource = null;
        }
    }
}
