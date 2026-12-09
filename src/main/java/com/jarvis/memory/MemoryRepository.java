package com.jarvis.memory;

import com.jarvis.dao.MemoryDao;
import com.jarvis.model.MemoryCategory;
import com.jarvis.model.MemoryItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Persistence and deduplication repository for long-term operator memories.
 */
public class MemoryRepository {

    private static final Logger log = LoggerFactory.getLogger(MemoryRepository.class);

    private final MemoryDao memoryDao;
    private final Map<Long, MemoryItem> offlineCache = new ConcurrentHashMap<>();
    private final Map<Long, float[]> offlineEmbeddings = new ConcurrentHashMap<>();
    private final AtomicLong localIdSeq = new AtomicLong(50_000);

    public MemoryRepository(MemoryDao memoryDao) {
        this.memoryDao = memoryDao;
    }

    public MemoryItem saveOrUpdate(long userId, MemoryCategory category, String key, String content,
                                   int importance, String source, OffsetDateTime expiresAt) {
        String cleanKey = normalizeKey(key, content);
        if (memoryDao != null) {
            try {
                MemoryItem saved = memoryDao.upsertMemory(userId, category, cleanKey, content.trim(), importance, source, expiresAt);
                offlineCache.put(saved.id(), saved);
                return saved;
            } catch (SQLException e) {
                log.warn("Memory DB write failed, caching locally: {}", e.getMessage());
            }
        }
        // Offline fallback deduplication
        Optional<MemoryItem> existing = offlineCache.values().stream()
                .filter(m -> m.userId() == userId && m.category() == category && m.memoryKey().equalsIgnoreCase(cleanKey))
                .findFirst();
        long id = existing.map(MemoryItem::id).orElseGet(localIdSeq::incrementAndGet);
        MemoryItem item = new MemoryItem(
                id, userId, category, cleanKey, content.trim(), importance,
                source == null ? "CONVERSATION" : source, expiresAt, OffsetDateTime.now(), OffsetDateTime.now()
        );
        offlineCache.put(id, item);
        return item;
    }

    public MemoryItem updateById(long memoryId, MemoryCategory category, String key, String content, int importance) {
        if (memoryDao != null) {
            try {
                MemoryItem updated = memoryDao.updateMemoryById(memoryId, category, key, content, importance);
                offlineCache.put(updated.id(), updated);
                return updated;
            } catch (SQLException e) {
                log.warn("Failed updating memory #{} in DB: {}", memoryId, e.getMessage());
            }
        }
        MemoryItem prev = offlineCache.get(memoryId);
        long userId = prev != null ? prev.userId() : 1L;
        MemoryItem updated = new MemoryItem(
                memoryId, userId, category, key, content, importance,
                prev != null ? prev.source() : "MANUAL", prev != null ? prev.expiresAt() : null,
                prev != null ? prev.createdAt() : OffsetDateTime.now(), OffsetDateTime.now()
        );
        offlineCache.put(memoryId, updated);
        return updated;
    }

    public void delete(long memoryId) {
        offlineCache.remove(memoryId);
        offlineEmbeddings.remove(memoryId);
        if (memoryDao != null) {
            try {
                memoryDao.deleteMemory(memoryId);
            } catch (SQLException e) {
                log.warn("Failed deleting memory #{} from DB: {}", memoryId, e.getMessage());
            }
        }
    }

    public List<MemoryItem> list(long userId, MemoryCategory category) {
        if (memoryDao != null) {
            try {
                memoryDao.purgeExpiredMemories(userId);
                return memoryDao.listMemories(userId, category);
            } catch (SQLException ignored) {
            }
        }
        return offlineCache.values().stream()
                .filter(m -> m.userId() == userId && (category == null || m.category() == category))
                .toList();
    }

    public List<MemoryItem> searchKeyword(long userId, String query) {
        if (memoryDao != null) {
            try {
                return memoryDao.searchKeyword(userId, query);
            } catch (SQLException ignored) {
            }
        }
        String q = query == null ? "" : query.toLowerCase(Locale.ROOT);
        return offlineCache.values().stream()
                .filter(m -> m.userId() == userId
                        && (m.memoryKey().toLowerCase(Locale.ROOT).contains(q)
                        || m.content().toLowerCase(Locale.ROOT).contains(q)))
                .toList();
    }

    public void saveEmbedding(long memoryId, String modelName, float[] vector) {
        if (vector == null || vector.length == 0) {
            return;
        }
        offlineEmbeddings.put(memoryId, vector);
        if (memoryDao != null) {
            try {
                memoryDao.upsertEmbedding(memoryId, modelName, vector);
            } catch (SQLException ignored) {
            }
        }
    }

    public Map<Long, float[]> loadEmbeddings(long userId) {
        if (memoryDao != null) {
            try {
                Map<Long, float[]> dbMap = memoryDao.loadEmbeddingsForUser(userId);
                if (!dbMap.isEmpty()) {
                    return dbMap;
                }
            } catch (SQLException ignored) {
            }
        }
        return new ConcurrentHashMap<>(offlineEmbeddings);
    }

    private String normalizeKey(String key, String content) {
        String candidate = (key == null || key.isBlank()) ? content : key;
        String slug = candidate.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\s_-]", "")
                .trim()
                .replaceAll("\\s+", "_");
        if (slug.length() > 64) {
            slug = slug.substring(0, 64);
        }
        return slug.isEmpty() ? "memory_entry" : slug;
    }
}
