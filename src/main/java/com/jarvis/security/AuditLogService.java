package com.jarvis.security;

import com.jarvis.dao.SecurityDao;
import com.jarvis.model.SecurityModels.ActivityLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicLong;

public class AuditLogService {

    private static final Logger log = LoggerFactory.getLogger(AuditLogService.class);

    private final SecurityDao securityDao;
    private final SecretManager secretManager;
    private final Deque<ActivityLog> fallbackLogs = new ConcurrentLinkedDeque<>();
    private final AtomicLong localSeq = new AtomicLong(1);

    public AuditLogService(SecurityDao securityDao, SecretManager secretManager) {
        this.securityDao = securityDao;
        this.secretManager = secretManager;
    }

    public void record(String category, String action, RiskLevel riskLevel, String outcome, String details, String actor) {
        String redactedDetails = secretManager.redact(details == null ? "" : details);
        RiskLevel level = riskLevel == null ? RiskLevel.LOW : riskLevel;
        log.info("[AUDIT] category={} action={} risk={} outcome={} actor={} details={}",
                category, action, level, outcome, actor, redactedDetails);

        try {
            if (securityDao != null) {
                ActivityLog persisted = securityDao.insertActivityLog(category, action, level, outcome, redactedDetails, actor);
                pushBuffer(persisted);
                return;
            }
        } catch (SQLException e) {
            log.debug("PostgreSQL offline during audit write, buffering locally: {}", e.getMessage());
        }

        pushBuffer(new ActivityLog(
                localSeq.getAndIncrement(),
                category,
                action,
                level,
                outcome,
                redactedDetails,
                actor == null ? "SYSTEM" : actor,
                OffsetDateTime.now()
        ));
    }

    public List<ActivityLog> recentLogs(int limit) {
        try {
            if (securityDao != null) {
                List<ActivityLog> dbLogs = securityDao.listActivityLogs(limit);
                if (!dbLogs.isEmpty()) {
                    return dbLogs;
                }
            }
        } catch (SQLException ignored) {
        }
        List<ActivityLog> copy = new ArrayList<>(fallbackLogs);
        return copy.subList(0, Math.min(limit, copy.size()));
    }

    private void pushBuffer(ActivityLog entry) {
        fallbackLogs.addFirst(entry);
        while (fallbackLogs.size() > 500) {
            fallbackLogs.removeLast();
        }
    }
}
