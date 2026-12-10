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
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.List;

/**
 * SCREEN 1 — PURE J.A.R.V.I.S ORBITAL HUD
 * Full-screen minimalist orbital core visualizer with live voice waveform, cinematic HUD subtitles,
 * hands-free auto-listening, and a sleek floating command pill at the bottom edge.
 */
public class MainAICoreView extends BorderPane {

    private final JarvisCore core;
    private final AICoreVisualizer visualizer;
    private final Label stateLabel;
    private final Label userSubtitleLabel;
    private final Label assistantSubtitleLabel;
    private final ComboBox<AIMode> modeSelector;
    private final TextField promptInput;

    public MainAICoreView(JarvisCore core) {
        this.core = core;
        getStyleClass().add("app-background");
        setPadding(new Insets(16, 28, 22, 28));

        // Central Large J.A.R.V.I.S Orbital Core
        this.visualizer = new AICoreVisualizer(470, 470);
        this.visualizer.setId("aiCoreVisualizer");

        this.stateLabel = new Label("IDLE • SAY \"HELLO JARVIS\"");
        stateLabel.setId("coreStateLabel");
        stateLabel.getStyleClass().add("section-header");

        // Minimalist Cinematic HUD Subtitles (2 lines below the orb)
        this.userSubtitleLabel = new Label("");
        userSubtitleLabel.getStyleClass().add("hud-subtitle-user");
        userSubtitleLabel.setWrapText(true);
        userSubtitleLabel.setMaxWidth(760);
        userSubtitleLabel.setAlignment(Pos.CENTER);

        String greeting = core.config().getString("jarvis.ui.greeting",
                "Good morning. All systems are operational. Say \"Hello JARVIS\" anytime.");
        this.assistantSubtitleLabel = new Label(greeting);
        assistantSubtitleLabel.getStyleClass().add("hud-subtitle-jarvis");
        assistantSubtitleLabel.setWrapText(true);
        assistantSubtitleLabel.setMaxWidth(820);
        assistantSubtitleLabel.setAlignment(Pos.CENTER);

        VBox centerStage = new VBox(12, visualizer, stateLabel, userSubtitleLabel, assistantSubtitleLabel);
        centerStage.setAlignment(Pos.CENTER);
        setCenter(centerStage);

        // Sleek Floating Command Pill at the bottom edge (minimal, unobtrusive)
        this.promptInput = new TextField();
        promptInput.setId("mainPromptInput");
        promptInput.getStyleClass().add("hud-command-input");
        promptInput.setPromptText("Say \"Hello JARVIS\" or type a command...");
        promptInput.setOnAction(e -> submitPrompt(promptInput.getText()));
        HBox.setHgrow(promptInput, Priority.ALWAYS);

        Button btnSend = new Button("→");
        btnSend.setId("btnTransmitPrompt");
        btnSend.getStyleClass().add("primary-button");
        btnSend.setOnAction(e -> submitPrompt(promptInput.getText()));

        Button btnInterrupt = new Button("■");
        btnInterrupt.setId("btnInterrupt");
        btnInterrupt.getStyleClass().add("danger-button");
        btnInterrupt.setOnAction(e -> {
            core.voice().interruptSpeaking();
            core.setAssistantState(AssistantState.IDLE);
        });

        this.modeSelector = new ComboBox<>();
        modeSelector.setId("coreModeSelector");
        modeSelector.getItems().addAll(AIMode.LOCAL, AIMode.CLOUD, AIMode.HYBRID);
        modeSelector.setValue(core.aiRegistry().currentMode());
        modeSelector.setOnAction(e -> {
            core.aiRegistry().setCurrentMode(modeSelector.getValue());
            refreshTelemetry();
        });

        HBox commandPill = new HBox(8, promptInput, modeSelector, btnInterrupt, btnSend);
        commandPill.setAlignment(Pos.CENTER);
        commandPill.getStyleClass().add("hud-command-pill");
        commandPill.setMaxWidth(640);

        HBox bottomBar = new HBox(commandPill);
        bottomBar.setAlignment(Pos.CENTER);
        bottomBar.setPadding(new Insets(10, 0, 0, 0));
        setBottom(bottomBar);

        // Wire reactive state, audio waveform, and hands-free turn subtitles
        core.addStateListener(st -> JarvisAsync.ui(() -> {
            visualizer.setAssistantState(st);
            String labelText = st == AssistantState.IDLE
                    ? "IDLE • SAY \"HELLO JARVIS\""
                    : st.label().toUpperCase();
            stateLabel.setText(labelText);
            refreshTelemetry();
        }));

        core.voice().addAudioLevelListener(rms -> JarvisAsync.ui(() -> visualizer.setAudioAmplitude(rms)));

        core.voice().addTurnCompletedListener(() -> JarvisAsync.ui(this::syncSubtitlesFromLatestTurn));
        refreshTelemetry();
    }

    public void submitPrompt(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return;
        }
        String text = rawText.trim();
        promptInput.clear();
        userSubtitleLabel.setText("\"" + text + "\"");
        assistantSubtitleLabel.setText("Processing...");

        StringBuilder streamed = new StringBuilder();
        JarvisAsync.run(
                () -> core.processUserMessage(text, true, token -> JarvisAsync.ui(() -> {
                    streamed.append(token);
                    assistantSubtitleLabel.setText(trimForHud(streamed.toString()));
                })),
                res -> {
                    if (streamed.isEmpty() && !res.responseText().isBlank()) {
                        assistantSubtitleLabel.setText(trimForHud(res.responseText()));
                    }
                    refreshTelemetry();
                },
                err -> assistantSubtitleLabel.setText("Error: " + err.getMessage())
        );
    }

    public void refreshTelemetry() {
        modeSelector.setValue(core.aiRegistry().currentMode());
        visualizer.setSubtitleTelemetry(core.aiRegistry().currentMode().name());
    }

    private void syncSubtitlesFromLatestTurn() {
        List<Message> msgs = core.conversationService().getMessages(core.ensureActiveConversation().id());
        String lastUser = "";
        String lastAssistant = "";
        for (int i = msgs.size() - 1; i >= 0; i--) {
            Message m = msgs.get(i);
            if (lastAssistant.isEmpty() && "ASSISTANT".equalsIgnoreCase(m.role())) {
                lastAssistant = m.content();
            } else if (lastUser.isEmpty() && "USER".equalsIgnoreCase(m.role())) {
                lastUser = m.content();
            }
            if (!lastUser.isEmpty() && !lastAssistant.isEmpty()) {
                break;
            }
        }
        if (!lastUser.isEmpty()) {
            userSubtitleLabel.setText("\"" + trimForHud(lastUser) + "\"");
        }
        if (!lastAssistant.isEmpty()) {
            assistantSubtitleLabel.setText(trimForHud(lastAssistant));
        }
    }

    private String trimForHud(String text) {
        if (text == null) {
            return "";
        }
        String singleLine = text.replaceAll("\\s+", " ").trim();
        return singleLine.length() > 240 ? singleLine.substring(0, 237) + "..." : singleLine;
    }
}
