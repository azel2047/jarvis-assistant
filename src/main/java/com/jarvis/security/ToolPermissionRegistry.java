package com.jarvis.security;

import com.jarvis.dao.SecurityDao;
import com.jarvis.model.SecurityModels.ToolPermission;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of all tool permissions classified into LOW, MEDIUM, and HIGH risk.
 * High-risk tools always require explicit operator confirmation and cannot be downgraded to unconfirmed execution.
 */
public class ToolPermissionRegistry {

    private static final Logger log = LoggerFactory.getLogger(ToolPermissionRegistry.class);

    private final SecurityDao securityDao;
    private final Map<String, ToolPermission> permissions = new ConcurrentHashMap<>();

    public ToolPermissionRegistry(SecurityDao securityDao) {
        this.securityDao = securityDao;
        seedBuiltInDefaults();
        reloadFromDatabase();
    }

    private void seedBuiltInDefaults() {
        registerDefault("open_application", "Launch an authorized or registered desktop application", RiskLevel.LOW, false);
        registerDefault("system_info", "Query CPU, memory, disk, OS, and active process metrics", RiskLevel.LOW, false);
        registerDefault("set_volume", "Adjust system speaker volume or mute state", RiskLevel.LOW, false);
        registerDefault("media_control", "Play, pause, or skip the active media player", RiskLevel.LOW, false);
        registerDefault("search_files", "Search files and read metadata in user directories", RiskLevel.LOW, false);
        registerDefault("read_file", "Read text content from a user-selected document", RiskLevel.LOW, false);
        registerDefault("capture_screen", "Capture active screen or region for OCR/visual analysis", RiskLevel.LOW, false);
        registerDefault("memory_store", "Save or retrieve user memories and notes", RiskLevel.LOW, false);
        registerDefault("web_intelligence", "Query weather, news, timezone, or web search adapters", RiskLevel.LOW, false);
        registerDefault("manage_reminder", "Create, list, or dismiss personal reminders", RiskLevel.LOW, false);

        registerDefault("create_folder", "Create a new directory on the local filesystem", RiskLevel.MEDIUM, false);
        registerDefault("copy_file", "Copy files between local directories", RiskLevel.MEDIUM, false);
        registerDefault("move_or_rename_file", "Move or rename existing files", RiskLevel.MEDIUM, true);
        registerDefault("execute_workflow", "Run an approved multi-step automation workflow", RiskLevel.MEDIUM, false);
        registerDefault("close_application", "Close or terminate a running desktop application", RiskLevel.MEDIUM, true);
        registerDefault("lock_workstation", "Lock the operating system session", RiskLevel.MEDIUM, true);

        registerDefault("delete_file", "Permanently delete a file or folder from disk", RiskLevel.HIGH, true);
        registerDefault("run_shell_command", "Execute a shell command on the host OS", RiskLevel.HIGH, true);
        registerDefault("change_security_settings", "Modify tool permissions or security policies", RiskLevel.HIGH, true);
        registerDefault("external_publish", "Send external messages or transfer sensitive content", RiskLevel.HIGH, true);
        registerDefault("send_whatsapp", "Send a WhatsApp message to a contact or phone number via WhatsApp Desktop", RiskLevel.HIGH, true);
    }

    private void registerDefault(String toolName, String description, RiskLevel risk, boolean confirm) {
        boolean mandatory = risk == RiskLevel.HIGH || confirm;
        permissions.put(toolName, new ToolPermission(0, toolName, description, risk, true, mandatory, OffsetDateTime.now()));
    }

    public final void reloadFromDatabase() {
        if (securityDao == null) {
            return;
        }
        try {
            for (ToolPermission tp : securityDao.listPermissions()) {
                boolean enforcedConfirm = tp.riskLevel() == RiskLevel.HIGH || tp.requireConfirmation();
                permissions.put(tp.toolName(), new ToolPermission(
                        tp.id(), tp.toolName(), tp.description(), tp.riskLevel(), tp.enabled(), enforcedConfirm, tp.updatedAt()
                ));
            }
        } catch (SQLException e) {
            log.debug("Using built-in tool permission defaults (DB unavailable): {}", e.getMessage());
        }
    }

    public ToolPermission getPermission(String toolName) {
        if ("desktop_input".equals(toolName)) {
            ToolPermission configured = permissions.get(toolName);
            return new ToolPermission(0, toolName, "Confirmed desktop input", RiskLevel.HIGH,
                    configured == null || configured.enabled(), true, OffsetDateTime.now());
        }
        // Unregistered/unknown tools default to HIGH risk with mandatory confirmation!
        return permissions.getOrDefault(toolName, new ToolPermission(
                0,
                toolName,
                "Unregistered external or dynamic tool",
                RiskLevel.HIGH,
                true,
                true,
                OffsetDateTime.now()
        ));
    }

    public ToolPermission updatePermission(String toolName, RiskLevel riskLevel, boolean enabled, boolean requireConfirmation) {
        ToolPermission existing = getPermission(toolName);
        boolean enforcedConfirmation = riskLevel == RiskLevel.HIGH || requireConfirmation;
        ToolPermission updated = new ToolPermission(
                existing.id(),
                toolName,
                existing.description(),
                riskLevel,
                enabled,
                enforcedConfirmation,
                OffsetDateTime.now()
        );
        if (securityDao != null) {
            try {
                updated = securityDao.upsertPermission(toolName, existing.description(), riskLevel, enabled, enforcedConfirmation);
            } catch (SQLException e) {
                log.warn("Failed persisting permission update to DB, applying in-memory: {}", e.getMessage());
            }
        }
        permissions.put(toolName, updated);
        return updated;
    }

    public List<ToolPermission> listAll() {
        List<ToolPermission> all = new ArrayList<>(permissions.values());
        all.sort(Comparator.comparing(ToolPermission::toolName));
        return all;
    }
}
