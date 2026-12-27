package com.jarvis.memory;

import com.jarvis.ai.AIProviderRegistry;
import com.jarvis.ai.LLMProvider;
import com.jarvis.model.AIMode;

import java.io.IOException;
import java.util.Locale;

/**
 * Generates semantic vector embeddings via local Ollama or configured Cloud embedding models when available,
 * and falls back seamlessly to a deterministic 256-dimensional L2-normalized character n-gram & token projection
 * so cosine-similarity semantic retrieval always functions even 100% offline.
 */
public class EmbeddingService {

    private static final int LOCAL_FALLBACK_DIMS = 256;

    private final AIProviderRegistry providerRegistry;

    public EmbeddingService(AIProviderRegistry providerRegistry) {
        this.providerRegistry = providerRegistry;
    }

    public record EmbeddingResult(String modelName, float[] vector) {
    }

    public EmbeddingResult embed(String text) {
        if (text == null || text.isBlank()) {
            return new EmbeddingResult("local-ngram-256", new float[LOCAL_FALLBACK_DIMS]);
        }

        if (providerRegistry != null) {
            LLMProvider local = providerRegistry.localProvider();
            if (local != null) {
                try {
                    float[] vec = local.embed(text);
                    if (vec != null && vec.length > 0) {
                        return new EmbeddingResult("ollama-embed", normalize(vec));
                    }
                } catch (IOException ignored) {
                }
            }
            if (providerRegistry.currentMode() != AIMode.LOCAL
                    && providerRegistry.isAllowCloudInHybrid() && !providerRegistry.isPrivacySensitive(text)) {
                LLMProvider cloud = providerRegistry.cloudProvider();
                if (cloud != null) {
                    try {
                        float[] vec = cloud.embed(text);
                        if (vec != null && vec.length > 0) {
                            return new EmbeddingResult("cloud-embed", normalize(vec));
                        }
                    } catch (IOException ignored) {
                    }
                }
            }
        }

        return new EmbeddingResult("local-ngram-256", computeDeterministicSemanticVector(text));
    }

    public float[] computeDeterministicSemanticVector(String text) {
        float[] vec = new float[LOCAL_FALLBACK_DIMS];
        String normalized = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ").trim();
        String[] tokens = normalized.split("\\s+");

        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            int h = Math.abs(token.hashCode());
            vec[h % LOCAL_FALLBACK_DIMS] += 2.0f;
            String padded = "_" + token + "_";
            for (int i = 0; i <= padded.length() - 3; i++) {
                String trigram = padded.substring(i, i + 3);
                int th = Math.abs(trigram.hashCode());
                vec[th % LOCAL_FALLBACK_DIMS] += 1.0f;
            }
        }
        return normalize(vec);
    }

    public double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) {
            return 0.0;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private float[] normalize(float[] vec) {
        double sumSq = 0.0;
        for (float v : vec) {
            sumSq += v * v;
        }
        if (sumSq == 0.0) {
            return vec;
        }
        float norm = (float) Math.sqrt(sumSq);
        float[] out = new float[vec.length];
        for (int i = 0; i < vec.length; i++) {
            out[i] = vec[i] / norm;
        }
        return out;
    }
}
