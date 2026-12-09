package com.jarvis.model;

import java.time.OffsetDateTime;

public record Reminder(
        long id,
        long userId,
        String title,
        String notes,
        OffsetDateTime remindAt,
        boolean triggered,
        boolean dismissed,
        String recurrence,
        OffsetDateTime createdAt
) {
}
