package com.jarvis.controller;

import com.jarvis.core.JarvisCore;
import com.jarvis.model.SecurityModels.ActionApproval;
import com.jarvis.ui.JarvisAsync;
import com.jarvis.ui.views.AIConfigView;
import com.jarvis.ui.views.AutomationCenterView;
import com.jarvis.ui.views.ComputerVisionView;
import com.jarvis.ui.views.ConversationCenterView;
import com.jarvis.ui.views.IntelligenceCenterView;
import com.jarvis.ui.views.MainAICoreView;
import com.jarvis.ui.views.MemoryCenterView;
import com.jarvis.ui.views.SecurityCenterView;
import com.jarvis.ui.views.SettingsView;
import com.jarvis.ui.views.SystemControlView;
import com.jarvis.ui.views.VoiceLabView;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * FXML Controller for main_shell.fxml orchestrating navigation across all 11 screens,
 * top telemetry badges, global microphone mute, notification center, quick command overlay,
 * and interactive HIGH/MEDIUM-risk security approval dialogs.
 */
public class MainShellController {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    @FXML private BorderPane rootShell;
    @FXML private VBox navRail;
    @FXML private StackPane contentHost;

    @FXML private Label stateBadge;
    @FXML private Label providerBadge;
    @FXML private Label micPrivacyBadge;
    @FXML private Label dbBadge;
    @FXML private Label privacyFooterLabel;

    @FXML private Button btnGlobalMute;
    @FXML private Button btnQuickCommand;
    @FXML private Button btnNotifications;

    @FXML private Button navMainCore;
    @FXML private Button navConversations;
    @FXML private Button navMemory;
    @FXML private Button navSystem;
    @FXML private Button navAutomation;
    @FXML private Button navVision;
    @FXML private Button navIntelligence;
    @FXML private Button navAiConfig;
    @FXML private Button navVoiceLab;
    @FXML private Button navSecurity;
    @FXML private Button navSettings;

    private JarvisCore core;
    private final List<String> notifications = new ArrayList<>();

    private MainAICoreView mainCoreView;
    private ConversationCenterView conversationView;
    private MemoryCenterView memoryView;
    private SystemControlView systemControlView;
    private AutomationCenterView automationView;
    private ComputerVisionView visionView;
    private IntelligenceCenterView intelligenceView;
    private AIConfigView aiConfigView;
    private VoiceLabView voiceLabView;
    private SecurityCenterView securityView;
    private SettingsView settingsView;

    public void bindCore(JarvisCore core) {
        this.core = core;

        this.mainCoreView = new MainAICoreView(core);
        this.conversationView = new ConversationCenterView(core);
        this.memoryView = new MemoryCenterView(core);
        this.systemControlView = new SystemControlView(core);
        this.automationView = new AutomationCenterView(core);
        this.visionView = new ComputerVisionView(core);
        this.intelligenceView = new IntelligenceCenterView(core);
        this.aiConfigView = new AIConfigView(core);
        this.voiceLabView = new VoiceLabView(core);
        this.securityView = new SecurityCenterView(core);
        this.settingsView = new SettingsView(core);

        // Wire interactive security confirmation modal for HIGH/MEDIUM-risk actions
        core.permissionManager().approvalService().setInteractiveApprovalHandler(this::promptOperatorApproval);

        // Wire notifications
        core.addNotificationListener((title, msg) -> JarvisAsync.ui(() -> {
            notifications.add(0, "[" + LocalTime.now().format(TIME_FMT) + "] " + title + " — " + msg);
            btnNotifications.setText("Alerts (" + notifications.size() + ")");
        }));

        core.addStateListener(st -> JarvisAsync.ui(this::refreshHeaderTelemetry));
        core.voice().addStateListener(vs -> JarvisAsync.ui(this::refreshHeaderTelemetry));

        refreshHeaderTelemetry();
        showMainCore();
    }

    private CompletableFuture<Boolean> promptOperatorApproval(ActionApproval approval) {
        CompletableFuture<Boolean> fut = new CompletableFuture<>();
        JarvisAsync.ui(() -> {
            ButtonType approveBtn = new ButtonType("Approve Action", ButtonBar.ButtonData.OK_DONE);
            ButtonType rejectBtn = new ButtonType("Reject", ButtonBar.ButtonData.CANCEL_CLOSE);

            Alert alert = new Alert(Alert.AlertType.CONFIRMATION, "", approveBtn, rejectBtn);
            alert.setTitle("J.A.R.V.I.S Security Authorization Gate");
            alert.setHeaderText("[" + approval.riskLevel() + " RISK] Confirmation Required: " + approval.toolName());
            alert.setContentText("Action: " + approval.actionSummary()
                    + "\nParameters: " + approval.parametersRedacted()
                    + "\nRequested By: " + approval.requestedBy());

            Optional<ButtonType> result = alert.showAndWait();
            fut.complete(result.isPresent() && result.get() == approveBtn);
            securityView.refreshAll();
        });
        return fut;
    }

    public void refreshHeaderTelemetry() {
        if (core == null) {
            return;
        }
        stateBadge.setText("STATE: " + core.assistantState().label().toUpperCase());
        providerBadge.setText("AI: " + core.aiRegistry().currentMode().name() + " • " + core.ollamaProvider().currentModel());

        boolean muted = core.voice().microphone().isMuted();
        boolean capturing = core.voice().microphone().isActivelyCapturing();
        if (muted) {
            micPrivacyBadge.setText("MIC: MUTED");
            btnGlobalMute.setText("Unmute Mic");
        } else if (capturing) {
            micPrivacyBadge.setText("MIC: ACTIVE CAPTURE (LOCAL)");
            btnGlobalMute.setText("Mute Mic");
        } else if (core.voice().isAlwaysListeningEnabled()) {
            micPrivacyBadge.setText("MIC: WAKE-WORD GUARD (LOCAL)");
            btnGlobalMute.setText("Mute Mic");
        } else {
            micPrivacyBadge.setText("MIC: STANDBY");
            btnGlobalMute.setText("Mute Mic");
        }

        JarvisAsync.run(
                () -> core.dbHealth().checkHealth(),
                rep -> dbBadge.setText(rep.healthy() ? "DB: POSTGRES ONLINE" : "DB: OFFLINE"),
                null
        );
    }

    @FXML
    public void onToggleMicMute() {
        boolean nextMute = !core.voice().microphone().isMuted();
        core.voice().microphone().setMuted(nextMute);
        if (nextMute) {
            core.voice().interruptSpeaking();
        }
        refreshHeaderTelemetry();
    }

    @FXML
    public void onOpenQuickCommand() {
        TextInputDialog dialog = new TextInputDialog();
        dialog.setTitle("J.A.R.V.I.S Quick Command Overlay");
        dialog.setHeaderText("Execute Immediate Natural Command (English / Bahasa Indonesia)");
        dialog.setContentText("Command:");
        dialog.showAndWait().ifPresent(cmd -> {
            if (!cmd.isBlank()) {
                showMainCore();
                mainCoreView.submitPrompt(cmd);
            }
        });
    }

    @FXML
    public void onToggleNotifications() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle("J.A.R.V.I.S Notification Center");
        dialog.setHeaderText("Recent System, Workflow & Reminder Alerts");
        String body = notifications.isEmpty()
                ? "No unread alerts. All subsystems nominal."
                : String.join("\n\n", notifications);
        dialog.setContentText(body);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.showAndWait();
    }

    @FXML public void showMainCore() { activateScreen(navMainCore, mainCoreView); mainCoreView.refreshTelemetry(); }
    @FXML public void showConversations() { activateScreen(navConversations, conversationView); conversationView.reloadConversations(""); }
    @FXML public void showMemory() { activateScreen(navMemory, memoryView); memoryView.refreshMemories(); }
    @FXML public void showSystemControl() { activateScreen(navSystem, systemControlView); systemControlView.refreshAll(); }
    @FXML public void showAutomation() { activateScreen(navAutomation, automationView); automationView.refreshLibraryAndHistory(); }
    @FXML public void showVision() { activateScreen(navVision, visionView); }
    @FXML public void showIntelligence() { activateScreen(navIntelligence, intelligenceView); }
    @FXML public void showAiConfig() { activateScreen(navAiConfig, aiConfigView); }
    @FXML public void showVoiceLab() { activateScreen(navVoiceLab, voiceLabView); }
    @FXML public void showSecurity() { activateScreen(navSecurity, securityView); securityView.refreshAll(); }
    @FXML public void showSettings() { activateScreen(navSettings, settingsView); }

    private void activateScreen(Button activeNavButton, Node view) {
        for (Node child : navRail.getChildren()) {
            if (child instanceof Button b) {
                b.getStyleClass().remove("nav-button-active");
            }
        }
        if (activeNavButton != null && !activeNavButton.getStyleClass().contains("nav-button-active")) {
            activeNavButton.getStyleClass().add("nav-button-active");
        }
        contentHost.getChildren().setAll(view);
        refreshHeaderTelemetry();
    }
}
