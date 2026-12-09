package com.jarvis.automation;

import com.jarvis.dao.WorkflowDao;
import com.jarvis.model.Workflow.WorkflowExecution;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

public class ExecutionHistory {

    private final WorkflowDao workflowDao;
    private final Deque<WorkflowExecution> recentInMemory = new ConcurrentLinkedDeque<>();

    public ExecutionHistory(WorkflowDao workflowDao) {
        this.workflowDao = workflowDao;
    }

    public void recordInMemory(WorkflowExecution execution) {
        if (execution != null) {
            recentInMemory.addFirst(execution);
            while (recentInMemory.size() > 100) {
                recentInMemory.removeLast();
            }
        }
    }

    public List<WorkflowExecution> listRecent(int limit) {
        if (workflowDao != null) {
            try {
                List<WorkflowExecution> db = workflowDao.listExecutions(limit);
                if (!db.isEmpty()) {
                    return db;
                }
            } catch (SQLException ignored) {
            }
        }
        List<WorkflowExecution> copy = new ArrayList<>(recentInMemory);
        return copy.subList(0, Math.min(limit, copy.size()));
    }
}
