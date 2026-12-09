package com.jarvis.model;

import java.time.OffsetDateTime;

public record MemoryItem(
        long id,
        long userId,
        MemoryCategory category,
        String memoryKey,
        String content,
        int importance,
        String source,
        OffsetDateTime expiresAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
