package com.jarvis.service;

import com.jarvis.dao.ConversationDao;
import com.jarvis.memory.ConversationSummarizer;
import com.jarvis.memory.MemoryService;
import com.jarvis.model.AIMode;
import com.jarvis.model.Conversation;
import com.jarvis.model.MemoryCategory;
import com.jarvis.model.Message;
import com.jarvis.service.ConversationJournal.Kind;
import com.jarvis.service.ConversationJournal.Operation;
import com.jarvis.service.ConversationJournal.State;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

public class ConversationService {
    public record StorageStatus(boolean databaseAvailable, int pendingOperations, String error) {}

    private static final Comparator<Message> MESSAGE_ORDER = Comparator.comparing(Message::createdAt)
            .thenComparingLong(m -> m.id() < 0 ? -m.id() : m.id());
    private final ConversationDao conversationDao;
    private final ConversationSummarizer summarizer;
    private final MemoryService memoryService;
    private final ConversationJournal journal;
    private volatile StorageStatus storageStatus = new StorageStatus(false, 0, null);

    public ConversationService(ConversationDao conversationDao, ConversationSummarizer summarizer, MemoryService memoryService) {
        this(conversationDao, summarizer, memoryService, Path.of(System.getProperty("user.home"), ".jarvis", "conversations"));
    }

    public ConversationService(ConversationDao conversationDao, ConversationSummarizer summarizer,
                               MemoryService memoryService, Path directory) {
        this.conversationDao = conversationDao;
        this.summarizer = summarizer;
        this.memoryService = memoryService;
        this.journal = new ConversationJournal(Objects.requireNonNull(directory));
        access(state -> { status(state, false, null); return null; });
    }

    public StorageStatus getStorageStatus() {
        return storageStatus;
    }

    public String storageStatus() {
        StorageStatus status = storageStatus;
        if (status.error() != null) return status.error();
        if (status.pendingOperations() > 0) return "Tersimpan lokal · " + status.pendingOperations() + " operasi menunggu sinkronisasi";
        return status.databaseAvailable() ? "Tersinkron ke database" : "Penyimpanan lokal";
    }

    public void synchronizePending() {
        access(state -> { synchronize(state); return null; });
    }

    public Conversation startNewConversation(long userId, String title, AIMode mode, String providerName, String modelName) {
        if (userId <= 0) throw new IllegalArgumentException("User ID must be positive");
        Objects.requireNonNull(mode, "AI mode");
        String cleanTitle = title == null || title.isBlank() ? "New Session" : title.trim();
        maxLength(cleanTitle, 255, "Title");
        maxLength(providerName, 100, "Provider");
        maxLength(modelName, 128, "Model");
        return access(state -> {
            OffsetDateTime now = OffsetDateTime.now();
            Conversation conversation = new Conversation(state.allocateId(), userId, cleanTitle, mode,
                    providerName, modelName, null, false, false, now, now);
            state.conversations.put(conversation.id(), conversation);
            state.pending.add(new Operation(UUID.randomUUID(), Kind.CREATE, conversation.id(), conversation, null, null, null));
            journal.save(state);
            synchronize(state);
            return state.conversations.get(conversation.id());
        });
    }

    public List<Conversation> listConversations(long userId) {
        return conversations(userId, null);
    }

    public List<Conversation> searchConversations(long userId, String query) {
        return conversations(userId, query == null || query.isBlank() ? null : query.trim().toLowerCase(Locale.ROOT));
    }

    private List<Conversation> conversations(long userId, String query) {
        return access(state -> {
            synchronize(state);
            Map<Long, Conversation> result = new HashMap<>();
            if (canReadDatabase(state)) {
                try {
                    reconcileAliases(state);
                    List<Conversation> stored = query == null ? conversationDao.listConversations(userId, 100)
                            : conversationDao.searchConversations(userId, query);
                    for (Conversation conversation : stored) {
                        long id = localId(state, conversation.id());
                        if (!state.deleted.contains(id)) {
                            Conversation local = copy(conversation, id, conversation.title(), conversation.summary(), conversation.updatedAt());
                            if (state.pending.stream().noneMatch(op -> op.conversationId() == id)) {
                                state.conversations.put(id, local);
                            }
                            result.put(id, local);
                        }
                    }
                    status(state, true, state.pending.isEmpty() ? null : "Sinkronisasi tertunda; percakapan tersimpan lokal");
                    journal.save(state);
                } catch (SQLException e) {
                    status(state, false, "Database tidak tersedia; percakapan tersimpan lokal");
                }
            }
            for (Conversation conversation : state.conversations.values()) {
                if (conversation.userId() == userId && !conversation.archived() && !state.deleted.contains(conversation.id())
                        && (query == null || matches(state, conversation, query))) result.put(conversation.id(), conversation);
            }
            return result.values().stream().filter(c -> c.userId() == userId && !c.archived())
                    .sorted(Comparator.comparing(Conversation::pinned).reversed()
                            .thenComparing(Conversation::updatedAt, Comparator.reverseOrder()))
                    .limit(query == null ? 100 : 50).toList();
        });
    }

    public void deleteConversation(long conversationId) {
        access(state -> {
            long id = localId(state, conversationId);
            requireId(id);
            if (!state.deleted.contains(id)) requireConversation(state, id);
            if (state.deleted.add(id)) {
                // Keep earlier operations: a previous commit may have succeeded without returning its result.
                state.pending.add(new Operation(UUID.randomUUID(), Kind.DELETE, id, null, null, null, null));
                state.conversations.remove(id);
                state.messages.remove(id);
                journal.save(state);
            }
            synchronize(state);
            return null;
        });
    }

    public Message appendMessage(long conversationId, String role, String content, String providerUsed,
                                 String modelUsed, String toolName, String toolInputJson, String toolStatus, long latencyMs) {
        String cleanRole = Objects.requireNonNull(role, "Message role").toUpperCase(Locale.ROOT);
        if (!Set.of("SYSTEM", "USER", "ASSISTANT", "TOOL").contains(cleanRole)) throw new IllegalArgumentException("Invalid message role");
        Objects.requireNonNull(content, "Message content");
        if (toolStatus != null && !Set.of("PENDING", "SUCCESS", "FAILED", "REJECTED").contains(toolStatus)) {
            throw new IllegalArgumentException("Invalid tool status");
        }
        maxLength(providerUsed, 100, "Provider");
        maxLength(modelUsed, 128, "Model");
        maxLength(toolName, 128, "Tool");
        return access(state -> {
            long id = localId(state, conversationId);
            requireConversation(state, id);
            Message message = new Message(state.allocateId(), id, cleanRole, content, providerUsed, modelUsed,
                    toolName, toolInputJson, toolStatus, Math.max(0, latencyMs), OffsetDateTime.now());
            state.messages.computeIfAbsent(id, ignored -> new ArrayList<>()).add(message);
            state.pending.add(new Operation(UUID.randomUUID(), Kind.MESSAGE, id, null, message, null, null));
            Conversation conversation = state.conversations.get(id);
            if (conversation != null) {
                state.conversations.put(id, copy(conversation, id, conversation.title(), conversation.summary(), message.createdAt()));
                if ("USER".equals(cleanRole) && "New Session".equals(conversation.title()) && !content.isBlank()) {
                    String title = content.replaceAll("\\s+", " ").trim();
                    metadata(state, id, title.length() > 48 ? title.substring(0, 48) + "..." : title, null);
                }
            }
            journal.save(state);
            synchronize(state);
            return message;
        });
    }

    public List<Message> getMessages(long conversationId) {
        return access(state -> {
            synchronize(state);
            long id = localId(state, conversationId);
            if (state.deleted.contains(id)) return List.of();
            Map<Long, Message> merged = new HashMap<>();
            Set<Long> appliedPendingIds = new java.util.HashSet<>();
            for (Message message : state.messages.getOrDefault(id, List.of())) merged.put(message.id(), message);
            for (Operation operation : state.pending) {
                if (operation.kind() == Kind.MESSAGE && operation.conversationId() == id) {
                    merged.put(operation.message().id(), operation.message());
                }
            }
            if (canReadDatabase(state)) {
                try { reconcileAliases(state); } catch (SQLException ignored) { }
            }
            long databaseId = databaseId(state, id);
            if (databaseId > 0 && canReadDatabase(state)) {
                try {
                    List<Operation> pendingMessages = state.pending.stream()
                            .filter(op -> op.kind() == Kind.MESSAGE && op.conversationId() == id).toList();
                    Map<UUID, Long> applied = conversationDao.findAppliedOperations(
                            pendingMessages.stream().map(Operation::id).toList());
                    for (Operation operation : pendingMessages) {
                        Long persistedId = applied.get(operation.id());
                        if (persistedId != null) {
                            merged.remove(operation.message().id());
                            appliedPendingIds.add(persistedId);
                            merged.put(persistedId, copy(operation.message(), persistedId, id));
                        }
                    }
                    for (Message message : conversationDao.listMessages(databaseId, 200)) {
                        merged.put(message.id(), copy(message, message.id(), id));
                    }
                    status(state, true, state.pending.isEmpty() ? null : "Sinkronisasi tertunda; percakapan tersimpan lokal");
                } catch (SQLException e) {
                    status(state, false, "Database tidak tersedia; percakapan tersimpan lokal");
                }
            }
            List<Message> messages = merged.values().stream().sorted(MESSAGE_ORDER).toList();
            // ponytail: cache the latest 200 acknowledged messages; pending messages are never evicted.
            Set<Long> pendingIds = state.pending.stream().filter(op -> op.kind() == Kind.MESSAGE)
                    .map(op -> op.message().id()).collect(java.util.stream.Collectors.toSet());
            pendingIds.addAll(appliedPendingIds);
            List<Message> cache = new ArrayList<>();
            for (int i = 0; i < messages.size(); i++) {
                if (i >= messages.size() - 200 || pendingIds.contains(messages.get(i).id())) cache.add(messages.get(i));
            }
            List<Message> durableCache = new ArrayList<>(cache.stream().filter(m -> !appliedPendingIds.contains(m.id())).toList());
            for (Operation operation : state.pending) {
                if (operation.kind() == Kind.MESSAGE && operation.conversationId() == id
                        && durableCache.stream().noneMatch(m -> m.id() == operation.message().id())) {
                    durableCache.add(operation.message());
                }
            }
            state.messages.put(id, durableCache);
            journal.save(state);
            return List.copyOf(cache);
        });
    }

    public Optional<String> summarizeAndStoreConversation(long userId, long conversationId) {
        List<Message> messages = getMessages(conversationId);
        if (messages.size() < 2) return Optional.empty();
        String summary = summarizer.summarize(messages);
        if (summary.isBlank()) return Optional.empty();
        access(state -> {
            long id = localId(state, conversationId);
            requireConversation(state, id);
            metadata(state, id, null, summary);
            journal.save(state);
            synchronize(state);
            return null;
        });
        memoryService.saveMemory(userId, MemoryCategory.CONVERSATION_SUMMARY,
                "conversation_" + conversationId, summary, 6, "SUMMARIZER");
        return Optional.of(summary);
    }

    private void synchronize(State state) {
        if (conversationDao == null) { status(state, false, null); return; }
        while (!state.pending.isEmpty()) {
            Operation operation = state.pending.getFirst();
            try {
                long id = operation.conversationId();
                long databaseId = databaseId(state, id);
                if (operation.kind() != Kind.CREATE && databaseId <= 0) throw new SQLException("Conversation has not synchronized");
                long result = switch (operation.kind()) {
                    case CREATE -> conversationDao.replayCreate(operation.id(), operation.conversation());
                    case MESSAGE -> conversationDao.replayMessage(operation.id(), databaseId, operation.message());
                    case DELETE -> conversationDao.replayDelete(operation.id(), databaseId);
                    case METADATA -> conversationDao.replayMetadata(operation.id(), databaseId, operation.title(), operation.summary());
                };
                if (result <= 0) throw new SQLException("Invalid synchronization result");
                if (operation.kind() == Kind.CREATE) state.aliases.put(id, result);
                if (operation.kind() == Kind.MESSAGE && !state.deleted.contains(id)) {
                    List<Message> messages = state.messages.getOrDefault(id, new ArrayList<>());
                    messages.replaceAll(message -> message.id() == operation.message().id() ? copy(message, result, id) : message);
                }
                state.pending.removeFirst();
                journal.save(state);
                status(state, true, null);
            } catch (SQLException e) {
                status(state, false, "Sinkronisasi tertunda; percakapan tersimpan lokal");
                return;
            }
        }
    }

    private boolean canReadDatabase(State state) {
        return conversationDao != null;
    }

    private void reconcileAliases(State state) throws SQLException {
        List<Operation> creates = state.pending.stream().filter(op -> op.kind() == Kind.CREATE).toList();
        if (creates.isEmpty()) return;
        Map<UUID, Long> applied = conversationDao.findAppliedOperations(creates.stream().map(Operation::id).toList());
        for (Operation operation : creates) {
            Long id = applied.get(operation.id());
            if (id != null && id > 0) state.aliases.put(operation.conversationId(), id);
        }
    }

    private void metadata(State state, long id, String title, String summary) {
        Conversation conversation = state.conversations.get(id);
        if (conversation != null) state.conversations.put(id, copy(conversation, id,
                title == null ? conversation.title() : title, summary == null ? conversation.summary() : summary,
                conversation.updatedAt()));
        state.pending.add(new Operation(UUID.randomUUID(), Kind.METADATA, id, null, null, title, summary));
    }

    private <T> T access(Function<State, T> action) {
        try {
            return journal.locked(action);
        } catch (IllegalStateException e) {
            storageStatus = new StorageStatus(false, storageStatus.pendingOperations(), e.getMessage());
            throw e;
        }
    }

    private void status(State state, boolean available, String error) {
        storageStatus = new StorageStatus(available, state.pending.size(), error);
    }

    private static long localId(State state, long id) {
        if (id > 0) for (var alias : state.aliases.entrySet()) if (alias.getValue() == id) return alias.getKey();
        return id;
    }

    private static long databaseId(State state, long id) {
        return id > 0 ? id : state.aliases.getOrDefault(id, id);
    }

    private static void requireId(long id) {
        if (id == 0) throw new IllegalArgumentException("Conversation ID cannot be zero");
    }

    private static void requireConversation(State state, long id) {
        requireId(id);
        if (state.deleted.contains(id)) throw new IllegalStateException("Percakapan sudah dihapus");
        if (id < 0 && !state.conversations.containsKey(id)) throw new IllegalArgumentException("Unknown local conversation");
    }

    private static void maxLength(String value, int maximum, String field) {
        if (value != null && value.length() > maximum) throw new IllegalArgumentException(field + " is too long");
    }

    private static boolean matches(State state, Conversation conversation, String query) {
        return conversation.title().toLowerCase(Locale.ROOT).contains(query)
                || state.messages.getOrDefault(conversation.id(), List.of()).stream()
                .anyMatch(message -> message.content().toLowerCase(Locale.ROOT).contains(query));
    }

    private static Conversation copy(Conversation c, long id, String title, String summary, OffsetDateTime updatedAt) {
        return new Conversation(id, c.userId(), title, c.aiMode(), c.providerName(), c.modelName(), summary,
                c.pinned(), c.archived(), c.createdAt(), updatedAt);
    }

    private static Message copy(Message m, long id, long conversationId) {
        return new Message(id, conversationId, m.role(), m.content(), m.providerUsed(), m.modelUsed(), m.toolName(),
                m.toolInputJson(), m.toolStatus(), m.latencyMs(), m.createdAt());
    }
}
