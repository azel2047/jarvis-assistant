package com.jarvis.ui.views;

import com.jarvis.core.JarvisCore;
import com.jarvis.database.DatabaseConfig;
import com.jarvis.model.ConfigModels.DeviceSettings;
import com.jarvis.model.MemoryCategory;
import com.jarvis.model.MemoryItem;
import com.jarvis.ui.JarvisAsync;
import com.jarvis.util.JsonUtil;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SCREEN 11 — SETTINGS
 * General operator profile & personality, startup/tray behavior, PostgreSQL database connection & migrations,
 * keyboard shortcuts, and full JSON Backup & Restore (never exporting secrets).
 */
public class SettingsView extends BorderPane {

    private final JarvisCore core;
    private final TextArea statusArea;

    public SettingsView(JarvisCore core) {
        this.core = core;
        setPadding(new Insets(18));

        Label header = new Label("SYSTEM SETTINGS & INFRASTRUCTURE");
        header.getStyleClass().add("screen-title");
        Label sub = new Label("Operator profile, startup lifecycle, PostgreSQL database health, shortcuts, and backup/restore");
        sub.getStyleClass().add("screen-subtitle");
        VBox topBox = new VBox(2, header, sub);
        BorderPane.setMargin(topBox, new Insets(0, 0, 14, 0));
        setTop(topBox);

        // Left: General, Personality, Startup & Shortcuts
        TextField displayNameField = new TextField("Primary Operator");
        ComboBox<String> languageBox = new ComboBox<>(FXCollections.observableArrayList("en", "id", "auto"));
        languageBox.setValue("en");

        ComboBox<String> personalityBox = new ComboBox<>(FXCollections.observableArrayList(
                core.promptManager().availablePersonalities().keySet()
        ));
        personalityBox.setValue(core.promptManager().activePersonality());

        CheckBox minimizeTrayCheck = new CheckBox("Minimize to System Tray when window closes");
        minimizeTrayCheck.setSelected(core.config().getBoolean("jarvis.ui.minimizeToTray", true));

        CheckBox launchStartupCheck = new CheckBox("Launch J.A.R.V.I.S automatically at OS login");
        TextField shortcutField = new TextField(core.config().getString("jarvis.ui.quickCommandShortcut", "Ctrl+Shift+Space"));

        Button btnSaveGeneral = new Button("Save General & UX Settings");
        btnSaveGeneral.setId("btnSaveGeneralSettings");
        btnSaveGeneral.getStyleClass().add("primary-button");
        btnSaveGeneral.setOnAction(e -> {
            core.promptManager().setActivePersonality(personalityBox.getValue());
            core.config().setProperty("jarvis.ui.minimizeToTray", String.valueOf(minimizeTrayCheck.isSelected()));
            core.config().setProperty("jarvis.ui.quickCommandShortcut", shortcutField.getText().trim());
            core.config().saveUserConfig();
            try {
                core.userDao().updateUserProfile(
                        core.activeUserId(), displayNameField.getText().trim(), languageBox.getValue(), "UTC", personalityBox.getValue()
                );
                core.settingsDao().saveDeviceSettings(new DeviceSettings(
                        0L, core.activeUserId(), core.voice().microphone().selectedDeviceName(), "DEFAULT",
                        true, minimizeTrayCheck.isSelected(), launchStartupCheck.isSelected(), shortcutField.getText().trim()
                ));
                logStatus("Saved operator profile and device settings to PostgreSQL.");
            } catch (Exception ex) {
                logStatus("Saved configuration locally (PostgreSQL sync note: " + ex.getMessage() + ")");
            }
        });

        VBox generalCard = new VBox(9,
                new Label("GENERAL, PERSONALITY & SHORTCUTS"),
                new Label("Operator Display Name"), displayNameField,
                new Label("Preferred Language"), languageBox,
                new Label("JARVIS Personality Profile"), personalityBox,
                minimizeTrayCheck,
                launchStartupCheck,
                new Label("Quick Command Overlay Shortcut (Also Ctrl+K)"), shortcutField,
                btnSaveGeneral
        );
        generalCard.getStyleClass().add("surface-panel");
        HBox.setHgrow(generalCard, Priority.ALWAYS);

        // Right: PostgreSQL Connection & Backup / Restore
        DatabaseConfig curDb = core.dbPool().config();
        TextField dbHost = new TextField(curDb.host());
        TextField dbPort = new TextField(String.valueOf(curDb.port()));
        TextField dbName = new TextField(curDb.databaseName());
        TextField dbUser = new TextField(curDb.username());
        PasswordField dbPass = new PasswordField();
        dbPass.setPromptText("Enter password (stored encrypted via SecretManager)");

        Button btnCheckDb = new Button("Check Database Health");
        btnCheckDb.setOnAction(e -> checkDbHealth());

        Button btnReconnectDb = new Button("Reconnect & Run Migrations");
        btnReconnectDb.getStyleClass().add("primary-button");
        btnReconnectDb.setOnAction(e -> {
            String pwd = dbPass.getText().isBlank() ? curDb.password() : dbPass.getText();
            if (!dbPass.getText().isBlank()) {
                core.secretManager().storeSecret("JARVIS_DB_PASSWORD", pwd);
            }
            DatabaseConfig next = new DatabaseConfig(
                    dbHost.getText().trim(),
                    Integer.parseInt(dbPort.getText().trim()),
                    dbName.getText().trim(),
                    dbUser.getText().trim(),
                    pwd,
                    10, 2, 5000
            );
            JarvisAsync.run(() -> {
                boolean ok = core.dbPool().reconfigure(next);
                int migs = ok ? core.migrationRunner().runMigrations() : 0;
                return "Connected=" + ok + " | Newly applied migrations=" + migs + "\n" + core.dbHealth().checkHealth().statusMessage();
            }, this::logStatus, err -> logStatus("Database reconnect failed: " + err.getMessage()));
        });

        Path defaultBackupPath = Path.of(System.getProperty("user.home", "."), ".jarvis", "backups", "jarvis_backup.json");
        TextField backupPathField = new TextField(defaultBackupPath.toString());

        Button btnBackup = new Button("Export Backup JSON");
        btnBackup.setOnAction(e -> exportBackup(Path.of(backupPathField.getText().trim())));

        Button btnRestore = new Button("Restore Backup JSON");
        btnRestore.setOnAction(e -> importBackup(Path.of(backupPathField.getText().trim())));

        this.statusArea = new TextArea();
        statusArea.setEditable(false);
        statusArea.setWrapText(true);
        statusArea.setPrefRowCount(6);

        VBox infraCard = new VBox(8,
                new Label("POSTGRESQL DATABASE CONNECTION"),
                new HBox(8, dbHost, dbPort),
                new HBox(8, dbName, dbUser),
                dbPass,
                new HBox(8, btnCheckDb, btnReconnectDb),
                new Label("BACKUP & RESTORE (MEMORIES & WORKFLOWS — SECRETS EXCLUDED)"),
                backupPathField,
                new HBox(8, btnBackup, btnRestore),
                statusArea
        );
        infraCard.getStyleClass().add("surface-panel");
        HBox.setHgrow(infraCard, Priority.ALWAYS);

        setCenter(new HBox(16, generalCard, infraCard));
        checkDbHealth();
    }

    private void checkDbHealth() {
        JarvisAsync.run(
                () -> core.dbHealth().checkHealth(),
                rep -> logStatus(rep.healthy()
                        ? rep.serverVersion() + " • " + rep.statusMessage() + " • Applied migrations: " + rep.appliedMigrations()
                        : rep.statusMessage() + "\n\n" + rep.recoveryInstructions()),
                err -> logStatus("Health check failed: " + err.getMessage())
        );
    }

    private void exportBackup(Path target) {
        JarvisAsync.run(() -> {
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("exportedAt", java.time.OffsetDateTime.now().toString());
            payload.put("aiMode", core.aiRegistry().currentMode().name());
            payload.put("memories", core.memoryService().listMemories(core.activeUserId(), null));
            Files.writeString(target, JsonUtil.toJson(payload), StandardCharsets.UTF_8);
            return "Exported sanitized backup (zero API keys) to " + target;
        }, this::logStatus, err -> logStatus("Backup failed: " + err.getMessage()));
    }

    @SuppressWarnings("unchecked")
    private void importBackup(Path source) {
        JarvisAsync.run(() -> {
            if (!Files.exists(source)) {
                return "Backup file not found: " + source;
            }
            String json = Files.readString(source, StandardCharsets.UTF_8);
            Map<String, Object> map = JsonUtil.toMap(json);
            Object memObj = map.get("memories");
            int restored = 0;
            if (memObj instanceof List<?> list) {
                for (Object raw : list) {
                    if (raw instanceof Map<?, ?> m) {
                        String cat = String.valueOf(m.get("category"));
                        String key = String.valueOf(m.get("memoryKey"));
                        String content = String.valueOf(m.get("content"));
                        core.memoryService().saveMemory(core.activeUserId(), MemoryCategory.valueOf(cat), key, content, 6, "RESTORE");
                        restored++;
                    }
                }
            }
            return "Restored " + restored + " memory records from " + source;
        }, this::logStatus, err -> logStatus("Restore failed: " + err.getMessage()));
    }

    private void logStatus(String msg) {
        statusArea.setText(msg);
    }
}
