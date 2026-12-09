package com.jarvis.automation;

import com.jarvis.model.Workflow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Background workflow scheduler supporting `DAILY@HH:mm` and `EVERY_<N>M` schedule expressions.
 */
public class AutomationScheduler implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AutomationScheduler.class);
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private final WorkflowService workflowService;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "jarvis-automation-scheduler");
        t.setDaemon(true);
        return t;
    });
    private final Map<Long, Long> lastTriggeredEpochMinute = new ConcurrentHashMap<>();
    private volatile boolean started = false;

    public AutomationScheduler(WorkflowService workflowService) {
        this.workflowService = workflowService;
    }

    public synchronized void start(long userId, Consumer<Workflow> triggerCallback) {
        if (started) {
            return;
        }
        started = true;
        scheduler.scheduleAtFixedRate(() -> {
            try {
                evaluateSchedules(userId, triggerCallback);
            } catch (Exception e) {
                log.warn("Scheduler tick error: {}", e.getMessage());
            }
        }, 15, 30, TimeUnit.SECONDS);
    }

    private void evaluateSchedules(long userId, Consumer<Workflow> triggerCallback) {
        long currentEpochMinute = System.currentTimeMillis() / 60_000L;
        String nowHhMm = LocalTime.now().format(HH_MM);

        for (Workflow wf : workflowService.listWorkflows(userId)) {
            if (!wf.enabled() || wf.scheduleCron() == null || wf.scheduleCron().isBlank()) {
                continue;
            }
            Long lastMin = lastTriggeredEpochMinute.get(wf.id());
            if (lastMin != null && lastMin == currentEpochMinute) {
                continue;
            }

            String spec = wf.scheduleCron().trim().toUpperCase();
            boolean due = false;
            if (spec.startsWith("DAILY@")) {
                String targetTime = spec.substring("DAILY@".length()).trim();
                due = nowHhMm.equals(targetTime);
            } else if (spec.startsWith("EVERY_") && spec.endsWith("M")) {
                try {
                    int mins = Integer.parseInt(spec.substring("EVERY_".length(), spec.length() - 1));
                    due = mins > 0 && (lastMin == null || (currentEpochMinute - lastMin) >= mins);
                } catch (NumberFormatException ignored) {
                }
            }

            if (due) {
                lastTriggeredEpochMinute.put(wf.id(), currentEpochMinute);
                log.info("Scheduled trigger firing workflow '{}'", wf.name());
                triggerCallback.accept(wf);
            }
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
