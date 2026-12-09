package com.jarvis.automation;

import com.jarvis.model.Workflow.WorkflowStepModel;
import com.jarvis.security.RiskLevel;
import com.jarvis.util.JsonUtil;

import java.util.Map;

public record WorkflowStep(
        int stepOrder,
        String stepName,
        String actionType,
        Map<String, Object> parameters,
        String conditionExpr,
        int maxRetries,
        int retryDelayMs,
        boolean requiresApproval,
        RiskLevel riskLevel
) {
    public static WorkflowStep fromModel(WorkflowStepModel model) {
        return new WorkflowStep(
                model.stepOrder(),
                model.stepName(),
                model.actionType(),
                JsonUtil.toMap(model.parametersJson()),
                model.conditionExpr(),
                model.maxRetries(),
                model.retryDelayMs(),
                model.requiresApproval(),
                model.riskLevel()
        );
    }

    public WorkflowStepModel toModel(long workflowId) {
        return new WorkflowStepModel(
                0L,
                workflowId,
                stepOrder,
                stepName,
                actionType,
                JsonUtil.toJson(parameters == null ? Map.of() : parameters),
                conditionExpr == null ? "ALWAYS" : conditionExpr,
                maxRetries,
                retryDelayMs,
                requiresApproval,
                riskLevel == null ? RiskLevel.LOW : riskLevel
        );
    }
}
