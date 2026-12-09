package com.jarvis.model;

import java.time.OffsetDateTime;

public record TaskItem(
        long id,
        long userId,
        Long projectId,
        String title,
        String description,
        String priority,
        String status,
        OffsetDateTime dueAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
