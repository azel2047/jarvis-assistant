package com.jarvis.memory;

import com.jarvis.memory.EmbeddingService.EmbeddingResult;
import com.jarvis.memory.MemoryExtractor.ExtractedMemory;
import com.jarvis.model.MemoryCategory;
import com.jarvis.model.MemoryItem;
import com.jarvis.security.AuditLogService;
import com.jarvis.security.RiskLevel;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * High-level Personal Memory Engine service supporting CRUD, semantic search, automatic extraction,
 * sensitive-secret rejection, global enable/disable toggle, and configurable retention policies.
 */
public class MemoryService {

    private final MemoryRepository repository;
    private final MemoryExtractor extractor;
    private final EmbeddingService embeddingService;
    private final ContextRetrievalService retrievalService;
    private final AuditLogService auditLogService;

    private volatile boolean memoryEnabled;
    private volatile int retentionDays;

    public MemoryService(MemoryRepository repository,
                         MemoryExtractor extractor,
                         EmbeddingService embeddingService,
                         ContextRetrievalService retrievalService,
                         AuditLogService auditLogService,
                         boolean memoryEnabled,
                         int retentionDays) {
        this.repository = repository;
        this.extractor = extractor;
        this.embeddingService = embeddingService;
        this.retrievalService = retrievalService;
        this.auditLogService = auditLogService;
        this.memoryEnabled = memoryEnabled;
        this.retentionDays = Math.max(1, retentionDays);
    }

    public Optional<MemoryItem> saveMemory(long userId, MemoryCategory category, String key, String content, int importance, String source) {
        if (!memoryEnabled) {
            return Optional.empty();
        }
        if (extractor.containsSensitiveInformation(content) || extractor.containsSensitiveInformation(key)) {
            auditLogService.record("MEMORY", "SENSITIVE_MEMORY_REJECTED", RiskLevel.MEDIUM, "DENIED",
                    "Refused to store sensitive credential or secret in memory", "MEMORY_ENGINE");
            return Optional.empty();
        }
        OffsetDateTime expiresAt = retentionDays > 0 ? OffsetDateTime.now().plusDays(retentionDays) : null;
        MemoryItem saved = repository.saveOrUpdate(userId, category, key, content, importance, source, expiresAt);
        EmbeddingResult emb = embeddingService.embed(saved.memoryKey() + ": " + saved.content());
        repository.saveEmbedding(saved.id(), emb.modelName(), emb.vector());
        auditLogService.record("MEMORY", "MEMORY_SAVED", RiskLevel.LOW, "SUCCESS",
                "Saved memory [" + category + "] key=" + saved.memoryKey(), "MEMORY_ENGINE");
        return Optional.of(saved);
    }

    public Optional<MemoryItem> tryExtractAndSave(long userId, String userUtterance) {
        if (!memoryEnabled) {
            return Optional.empty();
        }
        Optional<ExtractedMemory> extracted = extractor.extractFromUserUtterance(userUtterance);
        return extracted.flatMap(em -> saveMemory(userId, em.category(), em.key(), em.content(), em.importance(), "VOICE_OR_CHAT"));
    }

    public MemoryItem updateMemory(long memoryId, MemoryCategory category, String key, String content, int importance) {
        if (extractor.containsSensitiveInformation(content)) {
            throw new SecurityException("Cannot store sensitive credentials or secrets in Memory Center.");
        }
        MemoryItem updated = repository.updateById(memoryId, category, key, content, importance);
        EmbeddingResult emb = embeddingService.embed(updated.memoryKey() + ": " + updated.content());
        repository.saveEmbedding(updated.id(), emb.modelName(), emb.vector());
        auditLogService.record("MEMORY", "MEMORY_UPDATED", RiskLevel.LOW, "SUCCESS",
                "Updated memory #" + memoryId, "OPERATOR");
        return updated;
    }

    public void deleteMemory(long memoryId) {
        repository.delete(memoryId);
        auditLogService.record("MEMORY", "MEMORY_DELETED", RiskLevel.LOW, "SUCCESS",
                "Deleted memory #" + memoryId, "OPERATOR");
    }

    public List<MemoryItem> listMemories(long userId, MemoryCategory categoryFilter) {
        return repository.list(userId, categoryFilter);
    }

    public List<MemoryItem> searchMemories(long userId, String query) {
        if (query == null || query.isBlank()) {
            return listMemories(userId, null);
        }
        List<MemoryItem> semantic = retrievalService.retrieveRelevant(userId, query, 20);
        if (!semantic.isEmpty()) {
            return semantic;
        }
        return repository.searchKeyword(userId, query);
    }

    public List<MemoryItem> retrieveRelevantForContext(long userId, String userPrompt, int topK) {
        if (!memoryEnabled) {
            return List.of();
        }
        return retrievalService.retrieveRelevant(userId, userPrompt, topK);
    }

    public boolean isMemoryEnabled() {
        return memoryEnabled;
    }

    public void setMemoryEnabled(boolean memoryEnabled) {
        this.memoryEnabled = memoryEnabled;
    }

    public int getRetentionDays() {
        return retentionDays;
    }

    public void setRetentionDays(int retentionDays) {
        this.retentionDays = Math.max(1, retentionDays);
    }
}
