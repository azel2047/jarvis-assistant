package com.jarvis.automation;

import com.jarvis.dao.WorkflowDao;
import com.jarvis.model.Workflow;
import com.jarvis.model.Workflow.WorkflowStepModel;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public class WorkflowService {

    private final WorkflowDao workflowDao;
    private final Map<Long, Workflow> fallbackWorkflows = new ConcurrentHashMap<>();
    private final AtomicLong localIdSeq = new AtomicLong(1000);

    public WorkflowService(WorkflowDao workflowDao) {
        this.workflowDao = workflowDao;
    }

    public Workflow saveWorkflow(long userId, String name, String description, String triggerPhrase,
                                 String scheduleCron, boolean enabled, boolean requiresApproval,
                                 List<WorkflowStep> steps) {
        List<WorkflowStepModel> models = steps == null ? List.of()
                : steps.stream().map(s -> s.toModel(0L)).toList();
        if (workflowDao != null) {
            try {
                Workflow saved = workflowDao.saveWorkflowWithSteps(
                        userId, name, description, triggerPhrase, scheduleCron, enabled, requiresApproval, models
                );
                fallbackWorkflows.put(saved.id(), saved);
                return saved;
            } catch (SQLException ignored) {
            }
        }
        long id = localIdSeq.incrementAndGet();
        Workflow local = new Workflow(
                id, userId, name, description, triggerPhrase, scheduleCron, enabled, requiresApproval,
                models, OffsetDateTime.now(), OffsetDateTime.now()
        );
        fallbackWorkflows.put(id, local);
        return local;
    }

    public List<Workflow> listWorkflows(long userId) {
        if (workflowDao != null) {
            try {
                return workflowDao.listWorkflows(userId);
            } catch (SQLException ignored) {
            }
        }
        return new ArrayList<>(fallbackWorkflows.values());
    }

    public Optional<Workflow> findMatchingWorkflow(long userId, String utteranceOrName) {
        if (utteranceOrName == null || utteranceOrName.isBlank()) {
            return Optional.empty();
        }
        String q = utteranceOrName.trim().toLowerCase(Locale.ROOT);
        for (Workflow wf : listWorkflows(userId)) {
            if (!wf.enabled()) {
                continue;
            }
            if (wf.name().toLowerCase(Locale.ROOT).equals(q)
                    || q.contains(wf.name().toLowerCase(Locale.ROOT))
                    || (wf.triggerPhrase() != null && !wf.triggerPhrase().isBlank()
                    && q.contains(wf.triggerPhrase().toLowerCase(Locale.ROOT)))) {
                return Optional.of(wf);
            }
        }
        return Optional.empty();
    }

    public void deleteWorkflow(long workflowId) {
        fallbackWorkflows.remove(workflowId);
        if (workflowDao != null) {
            try {
                workflowDao.deleteWorkflow(workflowId);
            } catch (SQLException ignored) {
            }
        }
    }
}
