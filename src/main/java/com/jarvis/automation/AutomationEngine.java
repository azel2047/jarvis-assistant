package com.jarvis.automation;

import com.jarvis.model.Workflow;
import com.jarvis.model.Workflow.WorkflowExecution;

public class AutomationEngine implements AutoCloseable {

    private final WorkflowService workflowService;
    private final WorkflowExecutor workflowExecutor;
    private final AutomationScheduler scheduler;
    private final TaskRegistry taskRegistry;
    private final ExecutionHistory executionHistory;

    public AutomationEngine(WorkflowService workflowService,
                            WorkflowExecutor workflowExecutor,
                            AutomationScheduler scheduler,
                            TaskRegistry taskRegistry,
                            ExecutionHistory executionHistory) {
        this.workflowService = workflowService;
        this.workflowExecutor = workflowExecutor;
        this.scheduler = scheduler;
        this.taskRegistry = taskRegistry;
        this.executionHistory = executionHistory;
    }

    public void startScheduler(long userId) {
        scheduler.start(userId, wf -> runWorkflow(wf, "SCHEDULER"));
    }

    public WorkflowExecution runWorkflow(Workflow workflow, String triggeredBy) {
        WorkflowExecution result = workflowExecutor.execute(workflow, triggeredBy);
        executionHistory.recordInMemory(result);
        return result;
    }

    public boolean cancelExecution(long executionId) {
        return workflowExecutor.cancelExecution(executionId);
    }

    public WorkflowService workflows() {
        return workflowService;
    }

    public WorkflowExecutor executor() {
        return workflowExecutor;
    }

    public TaskRegistry tasks() {
        return taskRegistry;
    }

    public ExecutionHistory history() {
        return executionHistory;
    }

    @Override
    public void close() {
        scheduler.close();
    }
}
