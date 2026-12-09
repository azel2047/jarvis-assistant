package com.jarvis.model;

import java.time.OffsetDateTime;

public record User(
        long id,
        String username,
        String displayName,
        String preferredLanguage,
        String timezone,
        String personalityProfile,
        boolean active,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
