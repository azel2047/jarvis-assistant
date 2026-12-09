package com.jarvis.model;

import java.time.OffsetDateTime;

public record Message(
        long id,
        long conversationId,
        String role,
        String content,
        String providerUsed,
        String modelUsed,
        String toolName,
        String toolInputJson,
        String toolStatus,
        long latencyMs,
        OffsetDateTime createdAt
) {
}
