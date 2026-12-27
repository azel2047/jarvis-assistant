package com.jarvis.dao;

import com.jarvis.database.DatabaseConnectionPool;
import com.jarvis.model.AIMode;
import com.jarvis.model.Conversation;
import com.jarvis.model.Message;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConversationDaoTest {
    DatabaseConnectionPool pool;
    Connection connection;
    ConversationDao dao;

    @BeforeEach
    void setup() throws Exception {
        pool = mock(DatabaseConnectionPool.class);
        connection = mock(Connection.class);
        when(pool.getConnection()).thenReturn(connection);
        when(connection.getAutoCommit()).thenReturn(true);
        dao = new ConversationDao(pool);
    }

    @Test
    void selectsLatestWindowBeforeRestoringChronologicalOrder() throws Exception {
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet rows = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rows);
        assertTrue(dao.listMessages(7, 200).isEmpty());
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sql.capture());
        String query = sql.getValue();
        assertTrue(query.indexOf("ORDER BY created_at DESC, id DESC") < query.indexOf("LIMIT ?"));
        assertTrue(query.indexOf("LIMIT ?") < query.indexOf("ORDER BY created_at ASC, id ASC"));
        verify(statement).setLong(1, 7);
        verify(statement).setInt(2, 200);
        assertThrows(IllegalArgumentException.class, () -> dao.listMessages(7, 0));
    }

    @Test
    void duplicateOperationReturnsLedgerResultWithoutInsertingAgain() throws Exception {
        PreparedStatement claim = mock(PreparedStatement.class);
        PreparedStatement lookup = mock(PreparedStatement.class);
        ResultSet claimRows = mock(ResultSet.class);
        ResultSet previous = mock(ResultSet.class);
        when(connection.prepareStatement(startsWith("INSERT INTO conversation_sync_operations"))).thenReturn(claim);
        when(connection.prepareStatement(startsWith("SELECT result_id"))).thenReturn(lookup);
        when(claim.executeQuery()).thenReturn(claimRows);
        when(claimRows.next()).thenReturn(false);
        when(lookup.executeQuery()).thenReturn(previous);
        when(previous.next()).thenReturn(true);
        when(previous.getString("operation_kind")).thenReturn("CREATE");
        when(previous.getLong("result_id")).thenReturn(45L);
        UUID id = UUID.randomUUID();
        assertEquals(45, dao.replayCreate(id, conversation()));
        verify(claim).setObject(1, id);
        verify(lookup).setObject(1, id);
        verify(connection, never()).prepareStatement(startsWith("INSERT INTO conversations "));
        verify(connection).commit();
        verify(connection, never()).rollback();
    }

    @Test
    void operationAndMessageCommitTogether() throws Exception {
        PreparedStatement claim = statementWithResult(true, 0);
        PreparedStatement insert = statementWithResult(true, 88);
        PreparedStatement touch = mock(PreparedStatement.class);
        PreparedStatement finish = mock(PreparedStatement.class);
        when(connection.prepareStatement(startsWith("INSERT INTO conversation_sync_operations"))).thenReturn(claim);
        when(connection.prepareStatement(startsWith("INSERT INTO messages"))).thenReturn(insert);
        when(connection.prepareStatement(startsWith("UPDATE conversations"))).thenReturn(touch);
        when(connection.prepareStatement(startsWith("UPDATE conversation_sync_operations"))).thenReturn(finish);
        UUID id = UUID.randomUUID();
        Message message = new Message(-2, -1, "USER", "text", null, null, null, null, null, 0, OffsetDateTime.now());
        assertEquals(88, dao.replayMessage(id, 45, message));
        var order = inOrder(connection, claim, insert, touch, finish);
        order.verify(connection).setAutoCommit(false);
        order.verify(claim).executeQuery();
        order.verify(insert).executeQuery();
        order.verify(touch).executeUpdate();
        order.verify(finish).setLong(1, 88);
        order.verify(finish).setObject(2, id);
        order.verify(finish).executeUpdate();
        order.verify(connection).commit();
        order.verify(connection).setAutoCommit(true);
        verify(connection, never()).rollback();
    }

    @Test
    void failedInsertRollsBackLedgerClaim() throws Exception {
        PreparedStatement claim = statementWithResult(true, 0);
        when(connection.prepareStatement(startsWith("INSERT INTO conversation_sync_operations"))).thenReturn(claim);
        when(connection.prepareStatement(startsWith("INSERT INTO conversations "))).thenThrow(new SQLException("insert failed"));
        assertThrows(SQLException.class, () -> dao.replayCreate(UUID.randomUUID(), conversation()));
        verify(connection).rollback();
        verify(connection, never()).commit();
        verify(connection).setAutoCommit(true);
    }

    private PreparedStatement statementWithResult(boolean next, long id) throws Exception {
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet rows = mock(ResultSet.class);
        when(statement.executeQuery()).thenReturn(rows);
        when(rows.next()).thenReturn(next);
        when(rows.getLong(1)).thenReturn(id);
        return statement;
    }

    private Conversation conversation() {
        OffsetDateTime now = OffsetDateTime.now();
        return new Conversation(-1, 1, "Session", AIMode.LOCAL, null, null, null, false, false, now, now);
    }
}
