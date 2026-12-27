package com.jarvis.service;

import com.jarvis.dao.ConversationDao;
import com.jarvis.model.AIMode;
import com.jarvis.model.Conversation;
import com.jarvis.model.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConversationServiceTest {
    @TempDir Path directory;

    private ConversationService service(ConversationDao dao) {
        return new ConversationService(dao, null, null, directory);
    }

    private Conversation create(ConversationService service, long userId) {
        return service.startNewConversation(userId, "Session", AIMode.LOCAL, "local", "model");
    }

    private Message append(ConversationService service, long id, String content) {
        return service.appendMessage(id, "USER", content, null, null, null, null, null, 0);
    }

    private Conversation stored(long id, long userId) {
        OffsetDateTime now = OffsetDateTime.now();
        return new Conversation(id, userId, "Database", AIMode.LOCAL, null, null, null, false, false, now, now);
    }

    @Test
    void offlineRecoveryIsolationSearchAndNegativeIds() {
        ConversationService first = service(null);
        Conversation own = create(first, 1);
        create(first, 2);
        append(first, own.id(), "needle in message");
        ConversationService recovered = service(null);
        assertTrue(own.id() < 0);
        assertEquals(List.of(own.id()), recovered.listConversations(1).stream().map(Conversation::id).toList());
        assertEquals("needle in message", recovered.getMessages(own.id()).getFirst().content());
        assertEquals(1, recovered.searchConversations(1, "NEEDLE").size());
        assertTrue(recovered.searchConversations(2, "needle").isEmpty());
        assertTrue(create(recovered, 1).id() < own.id());
        assertFalse(recovered.getStorageStatus().databaseAvailable());
    }

    @Test
    void latestChronologicalCacheKeepsEveryPendingMessage() throws Exception {
        ConversationDao dao = mock(ConversationDao.class);
        ConversationService offline = service(null);
        Conversation conversation = create(offline, 1);
        for (int i = 0; i < 205; i++) append(offline, conversation.id(), "message-" + i);
        assertEquals(205, service(null).getMessages(conversation.id()).size());
        when(dao.replayCreate(any(), any())).thenReturn(71L);
        java.util.concurrent.atomic.AtomicLong ids = new java.util.concurrent.atomic.AtomicLong();
        when(dao.replayMessage(any(), eq(71L), any())).thenAnswer(invocation -> ids.incrementAndGet());
        ConversationService online = service(dao);
        List<Message> messages = online.getMessages(conversation.id());
        assertEquals(200, messages.size());
        assertEquals("message-5", messages.getFirst().content());
        assertEquals("message-204", messages.getLast().content());
        assertEquals(0, online.getStorageStatus().pendingOperations());
        assertEquals(200, service(null).getMessages(conversation.id()).size());
    }

    @Test
    void stableOperationIdsSurviveUnknownCommitAndRestart() throws Exception {
        ConversationDao dao = mock(ConversationDao.class);
        List<UUID> createIds = new ArrayList<>();
        List<UUID> messageIds = new ArrayList<>();
        when(dao.replayCreate(any(), any())).thenAnswer(invocation -> {
            createIds.add(invocation.getArgument(0));
            if (createIds.size() == 1) throw new SQLException("commit response lost");
            return 42L;
        });
        when(dao.replayMessage(any(), eq(42L), any())).thenAnswer(invocation -> {
            messageIds.add(invocation.getArgument(0));
            if (messageIds.size() == 1) throw new SQLException("commit response lost");
            return 93L;
        });
        Conversation conversation = create(service(dao), 1);
        append(service(dao), conversation.id(), "pending");
        ConversationService recovered = service(dao);
        recovered.synchronizePending();
        assertEquals(2, createIds.size());
        assertEquals(createIds.getFirst(), createIds.getLast());
        assertEquals(2, messageIds.size());
        assertEquals(messageIds.getFirst(), messageIds.getLast());
        assertEquals(0, recovered.getStorageStatus().pendingOperations());
        assertEquals(1, recovered.getMessages(conversation.id()).size());
        assertEquals(93L, recovered.getMessages(conversation.id()).getFirst().id());
    }

    @Test
    void mergesDatabaseAndLocalHistoriesAndPendingMessages() throws Exception {
        ConversationDao dao = mock(ConversationDao.class);
        ConversationService offline = service(null);
        Conversation local = create(offline, 1);
        append(offline, 100L, "pending");
        when(dao.replayCreate(any(), any())).thenThrow(new SQLException("offline writes"));
        when(dao.listConversations(1L, 100)).thenReturn(List.of(stored(100, 1)));
        Message previous = new Message(9, 100, "ASSISTANT", "previous", null, null, null, null, null, 0, OffsetDateTime.now().minusDays(1));
        when(dao.listMessages(100, 200)).thenReturn(List.of(previous));
        ConversationService service = service(dao);
        assertEquals(2, service.listConversations(1).size());
        assertEquals(List.of("previous", "pending"), service.getMessages(100).stream().map(Message::content).toList());
        assertTrue(service.listConversations(1).stream().anyMatch(c -> c.id() == local.id()));
    }

    @Test
    void uncertainMessageCommitIsNotDisplayedTwice() throws Exception {
        ConversationDao dao = mock(ConversationDao.class);
        append(service(null), 10, "one message");
        when(dao.replayMessage(any(), eq(10L), any())).thenThrow(new SQLException("lost reply"));
        when(dao.findAppliedOperations(anyList())).thenAnswer(invocation -> {
            List<UUID> ids = invocation.getArgument(0);
            return ids.isEmpty() ? Map.of() : Map.of(ids.getFirst(), 23L);
        });
        when(dao.listMessages(10, 200)).thenReturn(List.of(new Message(23, 10, "USER", "one message",
                null, null, null, null, null, 0, OffsetDateTime.now())));
        assertEquals(1, service(dao).getMessages(10).size());
    }

    @Test
    void tombstoneSurvivesRestartAndReplaysWithoutResurrection() throws Exception {
        ConversationDao dao = mock(ConversationDao.class);
        ConversationService offline = service(null);
        Conversation conversation = create(offline, 1);
        append(offline, conversation.id(), "private");
        offline.deleteConversation(conversation.id());
        ConversationService recovered = service(null);
        assertTrue(recovered.listConversations(1).isEmpty());
        assertTrue(recovered.getMessages(conversation.id()).isEmpty());
        assertThrows(IllegalStateException.class, () -> append(recovered, conversation.id(), "late result"));
        when(dao.replayCreate(any(), any())).thenReturn(42L);
        when(dao.replayMessage(any(), eq(42L), any())).thenReturn(93L);
        when(dao.replayDelete(any(), eq(42L))).thenReturn(42L);
        when(dao.listConversations(1, 100)).thenReturn(List.of(stored(42, 1)));
        ConversationService online = service(dao);
        online.synchronizePending();
        assertEquals(0, online.getStorageStatus().pendingOperations());
        assertTrue(online.listConversations(1).isEmpty());
        assertTrue(online.getMessages(42).isEmpty());
        var order = inOrder(dao);
        order.verify(dao).replayCreate(any(), any());
        order.verify(dao).replayMessage(any(), eq(42L), any());
        order.verify(dao).replayDelete(any(), eq(42L));
    }

    @Test
    void malformedJournalFailsClosedWithoutOverwriting() throws Exception {
        Path file = directory.resolve("journal.json");
        for (String malformed : List.of("{", "{}", "null")) {
            Files.writeString(file, malformed);
            assertThrows(IllegalStateException.class, () -> service(null));
            assertEquals(malformed, Files.readString(file));
        }
    }

    @Test
    void diskWriteFailureCannotReportSuccessfulSaveOrTouchDatabase() throws Exception {
        ConversationDao dao = mock(ConversationDao.class);
        ConversationService service = service(dao);
        Files.createDirectory(directory.resolve("journal.json"));
        assertThrows(IllegalStateException.class, () -> create(service, 1));
        verifyNoInteractions(dao);
        assertNotNull(service.getStorageStatus().error());
    }

    @Test
    void atomicRenameFailureRetainsPreviousState() throws Exception {
        ConversationDao dao = mock(ConversationDao.class);
        ConversationService service = service(dao);
        when(dao.replayCreate(any(), any())).thenAnswer(invocation -> {
            Files.move(directory.resolve("journal.json"), directory.resolve("saved.json"));
            Files.createDirectory(directory.resolve("journal.json"));
            return 42L;
        });
        assertThrows(IllegalStateException.class, () -> create(service, 1));
        Files.delete(directory.resolve("journal.json"));
        Files.move(directory.resolve("saved.json"), directory.resolve("journal.json"));
        assertEquals(1, service(null).listConversations(1).size());
        assertEquals(1, service(null).getStorageStatus().pendingOperations());
    }

    @Test
    void separateInstancesSerializeWritersAndApplyPrivatePermissions() throws Exception {
        ConversationService one = service(null);
        ConversationService two = service(null);
        long id = create(one, 1).id();
        try (var executor = Executors.newFixedThreadPool(4)) {
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                int n = i;
                futures.add(executor.submit(() -> append(n % 2 == 0 ? one : two, id, "message " + n)));
            }
            for (var future : futures) future.get();
        }
        List<Message> messages = service(null).getMessages(id);
        assertEquals(30, messages.size());
        assertEquals(30, messages.stream().map(Message::id).distinct().count());
        if (Files.getFileAttributeView(directory, PosixFileAttributeView.class) != null) {
            assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(directory));
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(directory.resolve("journal.json")));
        }
    }
}
