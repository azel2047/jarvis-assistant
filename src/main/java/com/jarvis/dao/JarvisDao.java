package com.jarvis.dao;

import java.sql.SQLException;

/**
 * Kontrak dasar DAO untuk seluruh entitas PostgreSQL pada J.A.R.V.I.S.
 */
public interface JarvisDao {

    String tableName();

    long countRows() throws SQLException;
}
