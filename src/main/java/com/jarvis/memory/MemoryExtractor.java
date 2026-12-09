package com.jarvis.memory;

import com.jarvis.model.MemoryCategory;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts explicit user memory statements (English & Indonesian) while strictly refusing to store
 * sensitive credentials, passwords, API keys, or financial card numbers.
 */
public class MemoryExtractor {

    private static final Pattern EXPLICIT_MEMORY_EN = Pattern.compile(
            "(?i)(?:hey\\s+jarvis[,\\s]+|jarvis[,\\s]+)?(?:please\\s+)?(?:remember\\s+that|remember|note\\s+that|save\\s+note)\\s+(.+)"
    );

    private static final Pattern EXPLICIT_MEMORY_ID = Pattern.compile(
            "(?i)(?:hey\\s+jarvis[,\\s]+|jarvis[,\\s]+)?(?:tolong\\s+)?(?:ingat\\s+bahwa|ingat|catat\\s+bahwa|simpan\\s+catatan)\\s+(.+)"
    );

    private static final Pattern SENSITIVE_SECRET_DETECTOR = Pattern.compile(
            "(?i)(password|kata\\s+sandi|api[_\\s-]?key|secret|sk-[a-z0-9]{12,}|bearer\\s+|credit\\s+card|\\b\\d{4}[- ]?\\d{4}[- ]?\\d{4}[- ]?\\d{4}\\b)"
    );

    public record ExtractedMemory(MemoryCategory category, String key, String content, int importance) {
    }

    public Optional<ExtractedMemory> extractFromUserUtterance(String utterance) {
        if (utterance == null || utterance.isBlank()) {
            return Optional.empty();
        }
        if (containsSensitiveInformation(utterance)) {
            return Optional.empty();
        }

        String fact = null;
        Matcher en = EXPLICIT_MEMORY_EN.matcher(utterance.trim());
        if (en.matches()) {
            fact = en.group(1).trim();
        } else {
            Matcher id = EXPLICIT_MEMORY_ID.matcher(utterance.trim());
            if (id.matches()) {
                fact = id.group(1).trim();
            }
        }

        if (fact == null || fact.length() < 3) {
            return Optional.empty();
        }
        if (fact.endsWith(".")) {
            fact = fact.substring(0, fact.length() - 1).trim();
        }

        MemoryCategory cat = classifyCategory(fact);
        String key = buildSemanticKey(fact);
        int importance = cat == MemoryCategory.USER_PREFERENCE || cat == MemoryCategory.PERSONAL_PROFILE ? 8 : 7;
        return Optional.of(new ExtractedMemory(cat, key, fact, importance));
    }

    public boolean containsSensitiveInformation(String text) {
        return text != null && SENSITIVE_SECRET_DETECTOR.matcher(text).find();
    }

    private MemoryCategory classifyCategory(String fact) {
        String lower = fact.toLowerCase(Locale.ROOT);
        if (lower.contains("prefer") || lower.contains("like") || lower.contains("favorite")
                || lower.contains("suka") || lower.contains("lebih memilih")) {
            return MemoryCategory.USER_PREFERENCE;
        }
        if (lower.contains("my name is") || lower.contains("i work as") || lower.contains("nama saya")
                || lower.contains("i live in") || lower.contains("saya tinggal")) {
            return MemoryCategory.PERSONAL_PROFILE;
        }
        if (lower.contains("project") || lower.contains("proyek") || lower.contains("repo")) {
            return MemoryCategory.PROJECT;
        }
        return MemoryCategory.IMPORTANT_FACT;
    }

    private String buildSemanticKey(String fact) {
        String[] words = fact.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", "").trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(words.length, 5); i++) {
            if (i > 0) {
                sb.append('_');
            }
            sb.append(words[i]);
        }
        return sb.isEmpty() ? "fact" : sb.toString();
    }
}
