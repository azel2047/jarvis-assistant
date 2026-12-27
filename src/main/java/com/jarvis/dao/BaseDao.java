package com.jarvis.dao;

import com.jarvis.database.DatabaseConnectionPool;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Abstract base DAO yang mengenkapsulasi koneksi HikariCP/JDBC dan menyediakan
 * template method countRows() berbasis abstract method tableName().
 */
public abstract class BaseDao implements JarvisDao {

    protected final DatabaseConnectionPool pool;

    protected BaseDao(DatabaseConnectionPool pool) {
        this.pool = pool;
    }

    protected Connection getConnection() throws SQLException {
        return pool.getConnection();
    }

    @Override
    public abstract String tableName();

    @Override
    public long countRows() throws SQLException {
        String sql = "SELECT COUNT(*) FROM " + tableName();
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }
}
