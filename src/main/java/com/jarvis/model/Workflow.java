package com.jarvis.model;

import com.jarvis.security.RiskLevel;

import java.time.OffsetDateTime;
import java.util.List;

public record Workflow(
        long id,
        long userId,
        String name,
        String description,
        String triggerPhrase,
        String scheduleCron,
        boolean enabled,
        boolean requiresApproval,
        List<WorkflowStepModel> steps,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
    public record WorkflowStepModel(
            long id,
            long workflowId,
            int stepOrder,
            String stepName,
            String actionType,
            String parametersJson,
            String conditionExpr,
            int maxRetries,
            int retryDelayMs,
            boolean requiresApproval,
            RiskLevel riskLevel
    ) {
    }

    public record WorkflowExecution(
            long id,
            long workflowId,
            String triggeredBy,
            String status,
            int stepsCompleted,
            int totalSteps,
            String executionLog,
            String errorMessage,
            OffsetDateTime startedAt,
            OffsetDateTime finishedAt
    ) {
    }
}
