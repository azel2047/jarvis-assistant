package com.jarvis.model;

import com.jarvis.security.RiskLevel;

import java.time.OffsetDateTime;

public final class SecurityModels {

    private SecurityModels() {
    }

    public record ToolPermission(
            long id,
            String toolName,
            String description,
            RiskLevel riskLevel,
            boolean enabled,
            boolean requireConfirmation,
            OffsetDateTime updatedAt
    ) {
    }

    public record ActionApproval(
            long id,
            String toolName,
            RiskLevel riskLevel,
            String actionSummary,
            String parametersRedacted,
            String status,
            String requestedBy,
            String decidedBy,
            OffsetDateTime decidedAt,
            OffsetDateTime createdAt
    ) {
    }

    public record ActivityLog(
            long id,
            String eventCategory,
            String eventAction,
            RiskLevel riskLevel,
            String outcome,
            String detailsRedacted,
            String actor,
            OffsetDateTime createdAt
    ) {
    }
}
