package com.jarvis.automation;

import com.jarvis.automation.TaskRegistry.StepOutcome;
import com.jarvis.dao.WorkflowDao;
import com.jarvis.model.Workflow;
import com.jarvis.model.Workflow.WorkflowExecution;
import com.jarvis.model.Workflow.WorkflowStepModel;
import com.jarvis.security.PermissionManager;
import com.jarvis.util.OSDetector;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Executes multi-step workflows sequentially with conditional evaluation, retry policies,
 * approval checkpoints, cancellation tokens, and persistent verifiable execution logs.
 */
public class WorkflowExecutor {

    private final TaskRegistry taskRegistry;
    private final WorkflowDao workflowDao;
    private final PermissionManager permissionManager;
    private final Map<Long, AtomicBoolean> activeCancellations = new ConcurrentHashMap<>();

    public WorkflowExecutor(TaskRegistry taskRegistry, WorkflowDao workflowDao, PermissionManager permissionManager) {
        this.taskRegistry = taskRegistry;
        this.workflowDao = workflowDao;
        this.permissionManager = permissionManager;
    }

    public WorkflowExecution execute(Workflow workflow, String triggeredBy) {
        List<WorkflowStepModel> stepModels = workflow.steps() == null ? List.of() : workflow.steps();
        WorkflowExecution exec = createExecutionRecord(workflow.id(), triggeredBy, stepModels.size());
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activeCancellations.put(exec.id(), cancelFlag);

        StringBuilder logBuilder = new StringBuilder();
        logBuilder.append("[").append(OffsetDateTime.now()).append("] Starting workflow '")
                .append(workflow.name()).append("' (steps=").append(stepModels.size()).append(")\n");

        try {
            // Check workflow-level permission/approval
            String wfPermTool = workflow.requiresApproval() ? "run_shell_command" : "execute_workflow";
            var wfDecision = permissionManager.authorize(
                    wfPermTool,
                    "Execute workflow '" + workflow.name() + "'",
                    "{\"workflow\":\"" + workflow.name() + "\"}",
                    triggeredBy
            );
            if (!wfDecision.permitted()) {
                logBuilder.append("Workflow denied at entry gate: ").append(wfDecision.reason()).append("\n");
                return finalizeExecution(exec.id(), workflow.id(), triggeredBy, "CANCELLED", 0, stepModels.size(), logBuilder.toString(), wfDecision.reason());
            }

            boolean previousSuccess = true;
            int completedCount = 0;

            for (WorkflowStepModel rawStep : stepModels) {
                if (cancelFlag.get()) {
                    logBuilder.append("Execution cancelled by operator before step ").append(rawStep.stepOrder()).append(".\n");
                    return finalizeExecution(exec.id(), workflow.id(), triggeredBy, "CANCELLED", completedCount, stepModels.size(), logBuilder.toString(), "Cancelled by user");
                }

                WorkflowStep step = WorkflowStep.fromModel(rawStep);
                if (!evaluateCondition(step.conditionExpr(), previousSuccess)) {
                    logBuilder.append("Step ").append(step.stepOrder()).append(" [").append(step.stepName())
                            .append("] SKIPPED (condition ").append(step.conditionExpr()).append(" not met)\n");
                    completedCount++;
                    continue;
                }

                if (step.requiresApproval() || step.riskLevel().requiresMandatoryConfirmation()) {
                    updateExecutionProgress(exec.id(), "AWAITING_APPROVAL", completedCount, logBuilder.toString());
                    boolean stepApproved = permissionManager.approvalService().requestApprovalBlocking(
                            "workflow_step:" + step.actionType(),
                            step.riskLevel(),
                            "Workflow '" + workflow.name() + "' step #" + step.stepOrder() + ": " + step.stepName(),
                            rawStep.parametersJson(),
                            triggeredBy,
                            45
                    );
                    if (!stepApproved) {
                        String msg = "Approval rejected at step #" + step.stepOrder() + " (" + step.stepName() + ")";
                        logBuilder.append(msg).append("\n");
                        return finalizeExecution(exec.id(), workflow.id(), triggeredBy, "FAILED", completedCount, stepModels.size(), logBuilder.toString(), msg);
                    }
                    updateExecutionProgress(exec.id(), "RUNNING", completedCount, logBuilder.toString());
                }

                StepOutcome outcome = runStepWithRetries(step, cancelFlag, logBuilder);
                previousSuccess = outcome.success();
                if (!outcome.success()) {
                    String err = "Step #" + step.stepOrder() + " (" + step.stepName() + ") failed: " + outcome.verifiedDetail();
                    logBuilder.append("FAILED -> ").append(err).append("\n");
                    return finalizeExecution(exec.id(), workflow.id(), triggeredBy, "FAILED", completedCount, stepModels.size(), logBuilder.toString(), err);
                }

                completedCount++;
                logBuilder.append("Step ").append(step.stepOrder()).append(" [").append(step.stepName())
                        .append("] VERIFIED: ").append(outcome.verifiedDetail()).append("\n");
                updateExecutionProgress(exec.id(), "RUNNING", completedCount, logBuilder.toString());
            }

            logBuilder.append("Workflow '").append(workflow.name()).append("' completed all steps successfully.\n");
            return finalizeExecution(exec.id(), workflow.id(), triggeredBy, "COMPLETED", completedCount, stepModels.size(), logBuilder.toString(), null);
        } finally {
            activeCancellations.remove(exec.id());
        }
    }

    public boolean cancelExecution(long executionId) {
        AtomicBoolean flag = activeCancellations.get(executionId);
        if (flag != null) {
            flag.set(true);
            return true;
        }
        return false;
    }

    private StepOutcome runStepWithRetries(WorkflowStep step, AtomicBoolean cancelFlag, StringBuilder logBuilder) {
        int attempts = Math.max(1, step.maxRetries() + 1);
        StepOutcome lastOutcome = new StepOutcome(false, "Not executed");
        for (int attempt = 1; attempt <= attempts; attempt++) {
            if (cancelFlag.get()) {
                return new StepOutcome(false, "Cancelled during retry");
            }
            lastOutcome = taskRegistry.executeAction(step.actionType(), step.parameters());
            if (lastOutcome.success()) {
                return lastOutcome;
            }
            if (attempt < attempts) {
                logBuilder.append("  Retry ").append(attempt).append("/").append(step.maxRetries())
                        .append(" for step '").append(step.stepName()).append("' after failure: ")
                        .append(lastOutcome.verifiedDetail()).append("\n");
                try {
                    Thread.sleep(Math.max(50, step.retryDelayMs()));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return new StepOutcome(false, "Interrupted during retry backoff");
                }
            }
        }
        return lastOutcome;
    }

    public boolean evaluateCondition(String expr, boolean previousSuccess) {
        if (expr == null || expr.isBlank() || "ALWAYS".equalsIgnoreCase(expr.trim())) {
            return true;
        }
        String trimmed = expr.trim();
        if ("PREVIOUS_SUCCESS".equalsIgnoreCase(trimmed)) {
            return previousSuccess;
        }
        if ("PREVIOUS_FAILED".equalsIgnoreCase(trimmed)) {
            return !previousSuccess;
        }
        if (trimmed.toUpperCase().startsWith("OS_EQUALS:")) {
            String targetOs = trimmed.substring("OS_EQUALS:".length()).trim();
            return OSDetector.current().name().equalsIgnoreCase(targetOs);
        }
        if (trimmed.toUpperCase().startsWith("FILE_EXISTS:")) {
            String file = OSDetector.expandUserPath(trimmed.substring("FILE_EXISTS:".length()).trim());
            return Files.exists(Path.of(file));
        }
        return true;
    }

    private WorkflowExecution createExecutionRecord(long workflowId, String triggeredBy, int totalSteps) {
        if (workflowDao != null) {
            try {
                return workflowDao.createExecution(workflowId, triggeredBy, totalSteps);
            } catch (SQLException ignored) {
            }
        }
        return new WorkflowExecution(
                System.currentTimeMillis(), workflowId, triggeredBy, "RUNNING",
                0, totalSteps, "", null, OffsetDateTime.now(), null
        );
    }

    private void updateExecutionProgress(long execId, String status, int stepsDone, String log) {
        if (workflowDao != null) {
            try {
                workflowDao.updateExecution(execId, status, stepsDone, log, null, false);
            } catch (SQLException ignored) {
            }
        }
    }

    private WorkflowExecution finalizeExecution(long execId, long workflowId, String triggeredBy, String status,
                                                int stepsDone, int totalSteps, String logText, String errorMsg) {
        if (workflowDao != null) {
            try {
                return workflowDao.updateExecution(execId, status, stepsDone, logText, errorMsg, true);
            } catch (SQLException ignored) {
            }
        }
        return new WorkflowExecution(
                execId, workflowId, triggeredBy, status, stepsDone, totalSteps,
                logText, errorMsg, OffsetDateTime.now(), OffsetDateTime.now()
        );
    }
}
