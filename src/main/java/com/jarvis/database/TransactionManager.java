package com.jarvis.database;

import java.sql.Connection;
import java.sql.SQLException;

public class TransactionManager {

    @FunctionalInterface
    public interface SqlCallback<T> {
        T execute(Connection connection) throws SQLException;
    }

    private final DatabaseConnectionPool pool;

    public TransactionManager(DatabaseConnectionPool pool) {
        this.pool = pool;
    }

    public <T> T inTransaction(SqlCallback<T> callback) throws SQLException {
        try (Connection conn = pool.getConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                T result = callback.execute(conn);
                conn.commit();
                return result;
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(originalAutoCommit);
            }
        }
    }
}
