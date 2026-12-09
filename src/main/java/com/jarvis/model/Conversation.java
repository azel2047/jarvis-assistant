package com.jarvis.model;

import java.time.OffsetDateTime;

public record Conversation(
        long id,
        long userId,
        String title,
        AIMode aiMode,
        String providerName,
        String modelName,
        String summary,
        boolean pinned,
        boolean archived,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
    @Override
    public String toString() {
        return title;
    }
}
