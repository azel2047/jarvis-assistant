package com.jarvis.memory;

import com.jarvis.model.MemoryItem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Retrieves the most relevant operator memories using hybrid cosine-similarity semantic scoring
 * combined with keyword overlap and importance weighting.
 */
public class ContextRetrievalService {

    private final MemoryRepository repository;
    private final EmbeddingService embeddingService;

    public ContextRetrievalService(MemoryRepository repository, EmbeddingService embeddingService) {
        this.repository = repository;
        this.embeddingService = embeddingService;
    }

    public List<MemoryItem> retrieveRelevant(long userId, String query, int topK) {
        List<MemoryItem> all = repository.list(userId, null);
        if (all.isEmpty()) {
            return List.of();
        }
        if (query == null || query.isBlank()) {
            return all.subList(0, Math.min(topK, all.size()));
        }

        float[] queryVec = embeddingService.embed(query).vector();
        float[] fallbackQueryVec = embeddingService.computeDeterministicSemanticVector(query);
        Map<Long, float[]> storedEmbeddings = repository.loadEmbeddings(userId);
        String[] queryTokens = query.toLowerCase(Locale.ROOT).split("\\s+");

        record ScoredMemory(MemoryItem item, double score) {
        }

        List<ScoredMemory> scored = new ArrayList<>();
        for (MemoryItem item : all) {
            float[] memVec = storedEmbeddings.get(item.id());
            double cosine = 0.0;
            if (memVec != null) {
                if (memVec.length == queryVec.length) {
                    cosine = embeddingService.cosineSimilarity(queryVec, memVec);
                } else if (memVec.length == fallbackQueryVec.length) {
                    cosine = embeddingService.cosineSimilarity(fallbackQueryVec, memVec);
                }
            } else {
                float[] computed = embeddingService.computeDeterministicSemanticVector(item.memoryKey() + " " + item.content());
                cosine = embeddingService.cosineSimilarity(fallbackQueryVec, computed);
            }

            double keywordScore = computeKeywordOverlap(item, queryTokens);
            double importanceBoost = item.importance() / 50.0;
            double totalScore = (cosine * 0.65) + (keywordScore * 0.35) + importanceBoost;

            if (totalScore >= 0.14) {
                scored.add(new ScoredMemory(item, totalScore));
            }
        }

        scored.sort(Comparator.comparingDouble(ScoredMemory::score).reversed());
        Map<Long, MemoryItem> deduplicated = new LinkedHashMap<>();
        for (ScoredMemory sm : scored) {
            deduplicated.put(sm.item().id(), sm.item());
            if (deduplicated.size() >= topK) {
                break;
            }
        }
        return new ArrayList<>(deduplicated.values());
    }

    private double computeKeywordOverlap(MemoryItem item, String[] tokens) {
        if (tokens.length == 0) {
            return 0.0;
        }
        String haystack = (item.memoryKey() + " " + item.content() + " " + item.category().name()).toLowerCase(Locale.ROOT);
        int hits = 0;
        int eligible = 0;
        for (String tok : tokens) {
            if (tok.length() < 3) {
                continue;
            }
            eligible++;
            if (haystack.contains(tok)) {
                hits++;
            }
        }
        return eligible == 0 ? 0.0 : (double) hits / eligible;
    }
}
