package com.jarvis.model;

import java.time.OffsetDateTime;

public record Project(
        long id,
        long userId,
        String name,
        String rootPath,
        String ideCommand,
        String description,
        String techStack,
        String status,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
