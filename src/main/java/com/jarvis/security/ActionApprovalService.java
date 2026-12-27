package com.jarvis.security;

import com.jarvis.dao.SecurityDao;
import com.jarvis.core.TaskCancellation;
import java.util.concurrent.CancellationException;
import com.jarvis.model.SecurityModels.ActionApproval;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Coordinates explicit user approval checkpoints for HIGH-risk and confirmation-gated MEDIUM-risk actions.
 */
public class ActionApprovalService {

    private static final Logger log = LoggerFactory.getLogger(ActionApprovalService.class);

    private final SecurityDao securityDao;
    private final SecretManager secretManager;
    private final AuditLogService auditLogService;
    private final Map<Long, CompletableFuture<Boolean>> pendingFutures = new ConcurrentHashMap<>();
    private final Map<Long, ActionApproval> localApprovals = new ConcurrentHashMap<>();
    private final AtomicLong localIdGenerator = new AtomicLong(10_000);

    private volatile Function<ActionApproval, CompletableFuture<Boolean>> interactiveApprovalHandler;

    public ActionApprovalService(SecurityDao securityDao, SecretManager secretManager, AuditLogService auditLogService) {
        this.securityDao = securityDao;
        this.secretManager = secretManager;
        this.auditLogService = auditLogService;
    }

    public void setInteractiveApprovalHandler(Function<ActionApproval, CompletableFuture<Boolean>> handler) {
        this.interactiveApprovalHandler = handler;
    }

    public boolean requestApprovalBlocking(String toolName, RiskLevel riskLevel, String summary, String rawParams, String requestedBy, long timeoutSeconds) {
        TaskCancellation.check();
        ActionApproval approval = createPendingApproval(toolName, riskLevel, summary, rawParams, requestedBy);
        CompletableFuture<Boolean> future = pendingFutures.get(approval.id());

        try (TaskCancellation.Registration registration = TaskCancellation.onCancel(() -> future.cancel(false))) {
            TaskCancellation.check();
            Function<ActionApproval, CompletableFuture<Boolean>> handler = this.interactiveApprovalHandler;
            if (handler != null) {
                CompletableFuture<Boolean> dialog = handler.apply(approval);
                future.whenComplete((approved, err) -> {
                    if (!dialog.isDone()) dialog.complete(false);
                });
                dialog.whenComplete((approved, err) ->
                        resolveApproval(approval.id(), err == null && Boolean.TRUE.equals(approved),
                                err == null ? "OPERATOR_MODAL" : "UI_ERROR"));
            }
            boolean approved = Boolean.TRUE.equals(future.get(Math.max(1, timeoutSeconds), TimeUnit.SECONDS));
            TaskCancellation.check();
            return approved;
        } catch (InterruptedException e) {
            future.cancel(false);
            resolveApproval(approval.id(), false, "CANCELLED");
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            return false;
        } catch (CancellationException e) {
            future.cancel(false);
            resolveApproval(approval.id(), false, "CANCELLED");
            throw e;
        } catch (Exception e) {
            log.warn("Approval request #{} for '{}' failed or timed out: DENIED", approval.id(), toolName);
            resolveApproval(approval.id(), false, "TIMEOUT_OR_ERROR");
            TaskCancellation.check();
            return false;
        }
    }

    public ActionApproval createPendingApproval(String toolName, RiskLevel riskLevel, String summary, String rawParams, String requestedBy) {
        String redactedParams = secretManager.redact(rawParams == null ? "{}" : rawParams);
        ActionApproval created = null;
        if (securityDao != null) {
            try {
                created = securityDao.createApprovalRequest(toolName, riskLevel, summary, redactedParams, requestedBy);
            } catch (SQLException e) {
                log.debug("Persisting approval locally because DB is unreachable: {}", e.getMessage());
            }
        }
        if (created == null) {
            created = new ActionApproval(
                    localIdGenerator.incrementAndGet(),
                    toolName,
                    riskLevel,
                    summary,
                    redactedParams,
                    "PENDING",
                    requestedBy == null ? "AI_CORE" : requestedBy,
                    null,
                    null,
                    OffsetDateTime.now()
            );
        }
        localApprovals.put(created.id(), created);
        pendingFutures.put(created.id(), new CompletableFuture<>());
        auditLogService.record("SECURITY_APPROVAL", "APPROVAL_REQUESTED", riskLevel, "INFO",
                "Pending approval #" + created.id() + " for " + toolName + ": " + summary, requestedBy);
        return created;
    }

    public synchronized ActionApproval resolveApproval(long approvalId, boolean approved, String decidedBy) {
        ActionApproval previous = localApprovals.get(approvalId);
        if (previous != null && !"PENDING".equals(previous.status())) return previous;
        CompletableFuture<Boolean> future = pendingFutures.remove(approvalId);
        if (future != null && future.isCancelled()) {
            approved = false;
            decidedBy = "CANCELLED";
        }
        ActionApproval updated = null;
        if (securityDao != null) {
            try {
                updated = securityDao.decideApproval(approvalId, approved, decidedBy);
            } catch (SQLException ignored) {
            }
        }
        if (updated == null) {
            ActionApproval prev = localApprovals.get(approvalId);
            if (prev != null) {
                updated = new ActionApproval(
                        prev.id(), prev.toolName(), prev.riskLevel(), prev.actionSummary(),
                        prev.parametersRedacted(), approved ? "APPROVED" : "REJECTED",
                        prev.requestedBy(), decidedBy, OffsetDateTime.now(), prev.createdAt()
                );
            }
        }
        if (updated != null) {
            localApprovals.put(approvalId, updated);
            auditLogService.record(
                    "SECURITY_APPROVAL",
                    approved ? "APPROVAL_GRANTED" : "APPROVAL_REJECTED",
                    updated.riskLevel(),
                    approved ? "SUCCESS" : "DENIED",
                    "Approval #" + approvalId + " (" + updated.toolName() + ") decided by " + decidedBy,
                    decidedBy
            );
        }
        if (future != null && !future.isDone()) {
            future.complete(approved);
        }
        return updated;
    }

    public List<ActionApproval> listPendingApprovals() {
        if (securityDao != null) {
            try {
                return securityDao.listApprovals("PENDING", 50);
            } catch (SQLException ignored) {
            }
        }
        return localApprovals.values().stream()
                .filter(a -> "PENDING".equals(a.status()))
                .toList();
    }

    public List<ActionApproval> listAllApprovals(int limit) {
        if (securityDao != null) {
            try {
                return securityDao.listApprovals(null, limit);
            } catch (SQLException ignored) {
            }
        }
        return new ArrayList<>(localApprovals.values());
    }
}
