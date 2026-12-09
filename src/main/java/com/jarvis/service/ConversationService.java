package com.jarvis.service;

import com.jarvis.dao.ConversationDao;
import com.jarvis.memory.ConversationSummarizer;
import com.jarvis.memory.MemoryService;
import com.jarvis.model.AIMode;
import com.jarvis.model.Conversation;
import com.jarvis.model.MemoryCategory;
import com.jarvis.model.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

public class ConversationService {

    private static final Logger log = LoggerFactory.getLogger(ConversationService.class);

    private final ConversationDao conversationDao;
    private final ConversationSummarizer summarizer;
    private final MemoryService memoryService;

    private final Map<Long, Conversation> fallbackConversations = new ConcurrentHashMap<>();
    private final Map<Long, List<Message>> fallbackMessages = new ConcurrentHashMap<>();
    private final AtomicLong localConvSeq = new AtomicLong(100);
    private final AtomicLong localMsgSeq = new AtomicLong(1000);

    public ConversationService(ConversationDao conversationDao,
                               ConversationSummarizer summarizer,
                               MemoryService memoryService) {
        this.conversationDao = conversationDao;
        this.summarizer = summarizer;
        this.memoryService = memoryService;
    }

    public Conversation startNewConversation(long userId, String title, AIMode mode, String providerName, String modelName) {
        String cleanTitle = (title == null || title.isBlank()) ? "New Session" : title.trim();
        if (conversationDao != null) {
            try {
                Conversation created = conversationDao.createConversation(userId, cleanTitle, mode, providerName, modelName);
                fallbackConversations.put(created.id(), created);
                return created;
            } catch (SQLException e) {
                log.warn("PostgreSQL offline while creating conversation, using session memory: {}", e.getMessage());
            }
        }
        long id = localConvSeq.incrementAndGet();
        Conversation local = new Conversation(
                id, userId, cleanTitle, mode, providerName, modelName, null, false, false,
                OffsetDateTime.now(), OffsetDateTime.now()
        );
        fallbackConversations.put(id, local);
        fallbackMessages.put(id, new CopyOnWriteArrayList<>());
        return local;
    }

    public List<Conversation> listConversations(long userId) {
        if (conversationDao != null) {
            try {
                return conversationDao.listConversations(userId, 100);
            } catch (SQLException ignored) {
            }
        }
        return new ArrayList<>(fallbackConversations.values());
    }

    public List<Conversation> searchConversations(long userId, String query) {
        if (query == null || query.isBlank()) {
            return listConversations(userId);
        }
        if (conversationDao != null) {
            try {
                return conversationDao.searchConversations(userId, query);
            } catch (SQLException ignored) {
            }
        }
        String q = query.toLowerCase();
        return fallbackConversations.values().stream()
                .filter(c -> c.title().toLowerCase().contains(q))
                .toList();
    }

    public void deleteConversation(long conversationId) {
        fallbackConversations.remove(conversationId);
        fallbackMessages.remove(conversationId);
        if (conversationDao != null) {
            try {
                conversationDao.deleteConversation(conversationId);
            } catch (SQLException ignored) {
            }
        }
    }

    public Message appendMessage(long conversationId, String role, String content, String providerUsed,
                                 String modelUsed, String toolName, String toolInputJson, String toolStatus, long latencyMs) {
        if (conversationDao != null) {
            try {
                Message saved = conversationDao.addMessage(
                        conversationId, role, content, providerUsed, modelUsed, toolName, toolInputJson, toolStatus, latencyMs
                );
                autoTitleIfNeeded(conversationId, role, content);
                return saved;
            } catch (SQLException e) {
                log.debug("Message fallback buffer used: {}", e.getMessage());
            }
        }
        Message local = new Message(
                localMsgSeq.incrementAndGet(), conversationId, role, content, providerUsed, modelUsed,
                toolName, toolInputJson, toolStatus, latencyMs, OffsetDateTime.now()
        );
        fallbackMessages.computeIfAbsent(conversationId, k -> new CopyOnWriteArrayList<>()).add(local);
        return local;
    }

    public List<Message> getMessages(long conversationId) {
        if (conversationDao != null) {
            try {
                return conversationDao.listMessages(conversationId, 200);
            } catch (SQLException ignored) {
            }
        }
        return new ArrayList<>(fallbackMessages.getOrDefault(conversationId, List.of()));
    }

    public Optional<String> summarizeAndStoreConversation(long userId, long conversationId) {
        List<Message> msgs = getMessages(conversationId);
        if (msgs.size() < 2) {
            return Optional.empty();
        }
        String summary = summarizer.summarize(msgs);
        if (summary.isBlank()) {
            return Optional.empty();
        }
        if (conversationDao != null) {
            try {
                conversationDao.updateConversationMetadata(conversationId, null, summary);
            } catch (SQLException ignored) {
            }
        }
        memoryService.saveMemory(userId, MemoryCategory.CONVERSATION_SUMMARY,
                "conversation_" + conversationId, summary, 6, "SUMMARIZER");
        return Optional.of(summary);
    }

    private void autoTitleIfNeeded(long conversationId, String role, String content) {
        if (!"USER".equalsIgnoreCase(role) || content == null || content.isBlank() || conversationDao == null) {
            return;
        }
        try {
            Optional<Conversation> conv = conversationDao.findById(conversationId);
            if (conv.isPresent() && "New Session".equals(conv.get().title())) {
                String clean = content.replaceAll("\\s+", " ").trim();
                String title = clean.length() > 48 ? clean.substring(0, 48) + "..." : clean;
                conversationDao.updateConversationMetadata(conversationId, title, null);
            }
        } catch (SQLException ignored) {
        }
    }
}
