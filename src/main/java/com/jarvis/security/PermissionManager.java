package com.jarvis.security;

import com.jarvis.model.SecurityModels.ToolPermission;

/**
 * Central authorization enforcement point. Every tool execution, file mutation, workflow step,
 * and shell command must pass through PermissionManager.authorize().
 */
public class PermissionManager {

    public record AuthorizationDecision(boolean permitted, String reason, RiskLevel riskLevel) {
    }

    private final ToolPermissionRegistry registry;
    private final ActionApprovalService approvalService;
    private final AuditLogService auditLogService;
    private final PromptInjectionGuard injectionGuard;
    private volatile long approvalTimeoutSeconds = 45;

    public PermissionManager(ToolPermissionRegistry registry,
                             ActionApprovalService approvalService,
                             AuditLogService auditLogService,
                             PromptInjectionGuard injectionGuard) {
        this.registry = registry;
        this.approvalService = approvalService;
        this.auditLogService = auditLogService;
        this.injectionGuard = injectionGuard;
    }

    public void setApprovalTimeoutSeconds(long timeoutSeconds) {
        this.approvalTimeoutSeconds = Math.max(1, timeoutSeconds);
    }

    public AuthorizationDecision authorize(String toolName, String actionSummary, String parametersJson, String actor) {
        com.jarvis.core.TaskCancellation.check();
        if (toolName == null || toolName.isBlank()) {
            auditLogService.record("PERMISSION", "EMPTY_TOOL", RiskLevel.HIGH, "DENIED", "Empty tool name blocked", actor);
            return new AuthorizationDecision(false, "Tool name is missing.", RiskLevel.HIGH);
        }

        // Check if parameters contain suspicious prompt-injection / privilege bypass payloads
        if (parametersJson != null && injectionGuard.containsDirectPromptAttack(parametersJson)) {
            auditLogService.record("SECURITY", "PROMPT_INJECTION_BLOCKED", RiskLevel.HIGH, "DENIED",
                    "Blocked suspicious privilege-escalation payload on tool " + toolName, actor);
            return new AuthorizationDecision(false, "Action blocked by prompt-injection security guard.", RiskLevel.HIGH);
        }

        ToolPermission perm = registry.getPermission(toolName);
        if (!perm.enabled()) {
            auditLogService.record("PERMISSION", toolName, perm.riskLevel(), "DENIED",
                    "Tool '" + toolName + "' is disabled in ToolPermissionRegistry", actor);
            return new AuthorizationDecision(false, "Tool '" + toolName + "' is disabled by security policy.", perm.riskLevel());
        }

        boolean needsApproval = perm.riskLevel().requiresMandatoryConfirmation() || perm.requireConfirmation();
        if (needsApproval) {
            boolean approved = approvalService.requestApprovalBlocking(
                    toolName,
                    perm.riskLevel(),
                    actionSummary,
                    parametersJson,
                    actor,
                    approvalTimeoutSeconds
            );
            if (!approved) {
                auditLogService.record("PERMISSION", toolName, perm.riskLevel(), "DENIED",
                        "User rejected or did not approve " + perm.riskLevel() + "-risk action: " + actionSummary, actor);
                return new AuthorizationDecision(
                        false,
                        "Explicit user confirmation required and was not granted for '" + toolName + "'.",
                        perm.riskLevel()
                );
            }
        }

        com.jarvis.core.TaskCancellation.check();
        auditLogService.record("PERMISSION", toolName, perm.riskLevel(), "SUCCESS",
                "Authorized action: " + actionSummary, actor);
        return new AuthorizationDecision(true, "Authorized", perm.riskLevel());
    }

    public PromptInjectionGuard injectionGuard() {
        return injectionGuard;
    }

    public ToolPermissionRegistry registry() {
        return registry;
    }

    public ActionApprovalService approvalService() {
        return approvalService;
    }

    public AuditLogService auditLogService() {
        return auditLogService;
    }
}
