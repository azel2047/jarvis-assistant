package com.jarvis.ui.views;

import com.jarvis.core.JarvisCore;
import com.jarvis.model.AIMode;
import com.jarvis.model.AssistantState;
import com.jarvis.model.Message;
import com.jarvis.ui.AICoreVisualizer;
import com.jarvis.ui.JarvisAsync;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * SCREEN 1 — MAIN AI CORE
 * Central reactive orbital & circular waveform visualization, active provider/model telemetry,
 * conversation stream, voice push-to-talk, speech interruption, and verified quick actions.
 */
public class MainAICoreView extends BorderPane {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final JarvisCore core;
    private final AICoreVisualizer visualizer;
    private final Label stateLabel;
    private final Label voiceIndicatorLabel;
    private final Label activeModelLabel;
    private final ComboBox<AIMode> modeSelector;
    private final TextArea conversationStream;
    private final TextField promptInput;
    private final CheckBox speakRepliesCheck;

    public MainAICoreView(JarvisCore core) {
        this.core = core;
        setPadding(new Insets(18));

        // Left/Center Orbital AI Core Panel
        this.visualizer = new AICoreVisualizer(340, 340);
        this.visualizer.setId("aiCoreVisualizer");

        this.stateLabel = new Label("SYSTEM STATE: IDLE");
        stateLabel.setId("coreStateLabel");
        stateLabel.getStyleClass().add("section-header");

        this.voiceIndicatorLabel = new Label("VOICE PIPELINE: STANDBY (LOCAL PRIVACY)");
        voiceIndicatorLabel.getStyleClass().add("muted-label");

        this.activeModelLabel = new Label("ACTIVE PROVIDER: " + core.aiRegistry().activeProviderSummary());
        activeModelLabel.getStyleClass().add("muted-label");

        this.modeSelector = new ComboBox<>();
        modeSelector.setId("coreModeSelector");
        modeSelector.getItems().addAll(AIMode.LOCAL, AIMode.CLOUD, AIMode.HYBRID);
        modeSelector.setValue(core.aiRegistry().currentMode());
        modeSelector.setOnAction(e -> {
            core.aiRegistry().setCurrentMode(modeSelector.getValue());
            refreshTelemetry();
        });

        Button btnMicSpeak = new Button("Push-to-Talk");
        btnMicSpeak.setId("btnPushToTalk");
        btnMicSpeak.getStyleClass().add("primary-button");
        btnMicSpeak.setOnAction(e -> triggerVoiceCapture());

        javafx.scene.control.ToggleButton btnHandsFree = new javafx.scene.control.ToggleButton("Hands-Free: OFF");
        btnHandsFree.setId("btnHandsFreeWake");
        btnHandsFree.setSelected(core.voice().isAlwaysListeningEnabled());
        btnHandsFree.setOnAction(e -> onToggleHandsFree(btnHandsFree));

        Button btnInterrupt = new Button("Interrupt");
        btnInterrupt.setId("btnInterrupt");
        btnInterrupt.getStyleClass().add("danger-button");
        btnInterrupt.setOnAction(e -> {
            core.voice().interruptSpeaking();
            core.setAssistantState(AssistantState.IDLE);
        });

        HBox voiceControls = new HBox(8, btnHandsFree, btnMicSpeak, btnInterrupt, modeSelector);
        voiceControls.setAlignment(Pos.CENTER);

        // Quick Actions Bar
        Button qaSysInfo = new Button("System Status");
        qaSysInfo.setOnAction(e -> submitPrompt("Show me the current system information"));

        Button qaDevEnv = new Button("Prepare Dev Env");
        qaDevEnv.setOnAction(e -> submitPrompt("Prepare my development environment"));

        Button qaScreen = new Button("Analyze Screen");
        qaScreen.setOnAction(e -> submitPrompt("Analyze my screen"));

        Button qaProjects = new Button("Summarize Projects");
        qaProjects.setOnAction(e -> submitPrompt("Summarize my current projects"));

        HBox quickActionsRow1 = new HBox(8, qaSysInfo, qaDevEnv);
        quickActionsRow1.setAlignment(Pos.CENTER);
        HBox quickActionsRow2 = new HBox(8, qaScreen, qaProjects);
        quickActionsRow2.setAlignment(Pos.CENTER);

        VBox coreOrbPanel = new VBox(10,
                visualizer,
                stateLabel,
                voiceIndicatorLabel,
                activeModelLabel,
                voiceControls,
                new Label("QUICK OPERATIONS"),
                quickActionsRow1,
                quickActionsRow2
        );
        coreOrbPanel.setAlignment(Pos.TOP_CENTER);
        coreOrbPanel.getStyleClass().add("surface-panel");
        coreOrbPanel.setPrefWidth(440);

        // Right Conversation Stream Panel
        Label chatHeader = new Label("OPERATIONAL CONVERSATION LINK");
        chatHeader.getStyleClass().add("section-header");

        this.speakRepliesCheck = new CheckBox("Voice TTS Response");
        speakRepliesCheck.setSelected(false);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox topChatRow = new HBox(10, chatHeader, spacer, speakRepliesCheck);
        topChatRow.setAlignment(Pos.CENTER_LEFT);

        this.conversationStream = new TextArea();
        conversationStream.setId("mainConversationStream");
        conversationStream.setEditable(false);
        conversationStream.setWrapText(true);
        VBox.setVgrow(conversationStream, Priority.ALWAYS);

        this.promptInput = new TextField();
        promptInput.setId("mainPromptInput");
        promptInput.setPromptText("Speak or enter instruction (English / Bahasa Indonesia)...");
        promptInput.setOnAction(e -> submitPrompt(promptInput.getText()));
        HBox.setHgrow(promptInput, Priority.ALWAYS);

        Button btnSend = new Button("Transmit");
        btnSend.setId("btnTransmitPrompt");
        btnSend.getStyleClass().add("primary-button");
        btnSend.setOnAction(e -> submitPrompt(promptInput.getText()));

        HBox inputBar = new HBox(10, promptInput, btnSend);
        inputBar.setAlignment(Pos.CENTER_LEFT);

        VBox rightPanel = new VBox(12, topChatRow, conversationStream, inputBar);
        rightPanel.getStyleClass().add("surface-panel");
        BorderPane.setMargin(rightPanel, new Insets(0, 0, 0, 16));

        setLeft(coreOrbPanel);
        setCenter(rightPanel);

        // Wire reactive state & audio listeners
        core.addStateListener(st -> JarvisAsync.ui(() -> {
            visualizer.setAssistantState(st);
            stateLabel.setText("SYSTEM STATE: " + st.label().toUpperCase());
            refreshTelemetry();
        }));

        core.voice().addStateListener(vs -> JarvisAsync.ui(() ->
                voiceIndicatorLabel.setText("VOICE PIPELINE: " + vs.name())));

        core.voice().addAudioLevelListener(rms -> JarvisAsync.ui(() -> visualizer.setAudioAmplitude(rms)));

        core.voice().addTurnCompletedListener(() -> JarvisAsync.ui(() ->
                rebuildStreamFromHistory(core.conversationService().getMessages(core.ensureActiveConversation().id()))));

        loadInitialGreetingAndHistory();
    }

    private void loadInitialGreetingAndHistory() {
        List<Message> existing = core.conversationService().getMessages(core.ensureActiveConversation().id());
        if (existing.isEmpty()) {
            String greeting = core.config().getString("jarvis.ui.greeting",
                    "Good morning. All systems are operational. How may I assist you today?");
            conversationStream.setText("[J.A.R.V.I.S] " + greeting + "\n\n");
        } else {
            rebuildStreamFromHistory(existing);
        }
    }

    public void submitPrompt(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return;
        }
        String text = rawText.trim();
        promptInput.clear();
        conversationStream.appendText("\n[OPERATOR] " + text + "\n[J.A.R.V.I.S] ");
        boolean speak = speakRepliesCheck.isSelected();

        StringBuilder streamed = new StringBuilder();
        JarvisAsync.run(
                () -> core.processUserMessage(text, speak, token -> JarvisAsync.ui(() -> {
                    streamed.append(token);
                    conversationStream.appendText(token);
                })),
                res -> {
                    if (streamed.isEmpty() && !res.responseText().isBlank()) {
                        conversationStream.appendText(res.responseText());
                    }
                    conversationStream.appendText("\n");
                    refreshTelemetry();
                },
                err -> conversationStream.appendText("\n[ERROR] " + err.getMessage() + "\n")
        );
    }

    private void onToggleHandsFree(javafx.scene.control.ToggleButton btnHandsFree) {
        boolean enable = btnHandsFree.isSelected();
        btnHandsFree.setDisable(true);
        JarvisAsync.run(
                () -> core.voice().setAlwaysListening(enable, 0.55),
                ok -> {
                    btnHandsFree.setDisable(false);
                    boolean active = enable && ok;
                    btnHandsFree.setSelected(active);
                    btnHandsFree.setText(active ? "Hands-Free: ON" : "Hands-Free: OFF");
                    btnHandsFree.getStyleClass().removeAll("badge-online");
                    if (active) {
                        btnHandsFree.getStyleClass().add("badge-online");
                        conversationStream.appendText("\n[VOICE] Hands-Free Wake-Word Guard ACTIVE — say \"Hello JARVIS\" or \"Hey JARVIS\" anytime.\n");
                    } else if (enable) {
                        conversationStream.appendText("\n[VOICE] Hands-Free could not start: no hardware microphone available.\n");
                    } else {
                        conversationStream.appendText("\n[VOICE] Hands-Free Wake-Word Guard paused.\n");
                    }
                },
                err -> {
                    btnHandsFree.setDisable(false);
                    btnHandsFree.setSelected(false);
                    btnHandsFree.setText("Hands-Free: OFF");
                    conversationStream.appendText("\n[VOICE ERROR] " + err.getMessage() + "\n");
                }
        );
    }

    private void triggerVoiceCapture() {
        voiceIndicatorLabel.setText("VOICE PIPELINE: LISTENING...");
        JarvisAsync.run(
                () -> core.voice().captureAndTranscribeOnce(),
                result -> {
                    if (!result.success() || result.text().isBlank()) {
                        conversationStream.appendText("\n[VOICE] " + result.diagnosticMessage()
                                + " — Configure whisper.cpp in 09 Voice Lab, or type directly below.\n");
                    } else {
                        conversationStream.appendText("\n[VOICE TRANSCRIPT (" + result.language() + ")] " + result.text() + "\n");
                        rebuildStreamFromHistory(core.conversationService().getMessages(core.ensureActiveConversation().id()));
                    }
                },
                err -> conversationStream.appendText("\n[VOICE ERROR] " + err.getMessage() + "\n")
        );
    }

    public void refreshTelemetry() {
        modeSelector.setValue(core.aiRegistry().currentMode());
        activeModelLabel.setText("ACTIVE PROVIDER: " + core.aiRegistry().activeProviderSummary());
        visualizer.setSubtitleTelemetry(core.aiRegistry().currentMode().name());
    }

    private void rebuildStreamFromHistory(List<Message> messages) {
        StringBuilder sb = new StringBuilder();
        for (Message m : messages) {
            String ts = m.createdAt() != null ? TIME_FMT.format(m.createdAt()) : "--:--";
            if ("TOOL".equalsIgnoreCase(m.role())) {
                sb.append("  ⚙ [TOOL ").append(m.toolName()).append(" • ").append(m.toolStatus()).append("]\n");
            } else {
                sb.append("[").append(ts).append(" ").append(m.role()).append("] ").append(m.content()).append("\n\n");
            }
        }
        conversationStream.setText(sb.toString());
        conversationStream.positionCaret(sb.length());
    }
}
