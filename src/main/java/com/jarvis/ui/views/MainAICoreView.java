package com.jarvis.ui.views;

import com.jarvis.core.JarvisCore;
import com.jarvis.model.AIMode;
import com.jarvis.model.AssistantState;
import com.jarvis.model.Message;
import com.jarvis.ui.AICoreVisualizer;
import com.jarvis.ui.JarvisAsync;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.awt.Rectangle;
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
    private final Button screenButton;
    private final Button pauseButton;
    private final Button microphoneButton;
    private long sessionGeneration;

    public MainAICoreView(JarvisCore core) {
        this.core = core;
        getStyleClass().add("app-background");
        setPadding(new Insets(16, 28, 22, 28));

        // Central Large J.A.R.V.I.S Orbital Core
        this.visualizer = new AICoreVisualizer(470, 470);
        this.visualizer.setId("aiCoreVisualizer");

        this.stateLabel = new Label("IDLE • SAY \"HELLO JARVIS\" OR PRESS SPACE");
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
        btnInterrupt.setText("Stop");
        btnInterrupt.setOnAction(e -> stopAll());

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

        screenButton = new Button("Start screen session");
        screenButton.setId("btnScreenSession");
        screenButton.getStyleClass().add("hud-icon-button");
        screenButton.setOnAction(e -> toggleScreenSession());
        pauseButton = new Button("Pause screen");
        pauseButton.setId("btnPauseScreen");
        pauseButton.getStyleClass().add("hud-icon-button");
        pauseButton.setOnAction(e -> {
            if (core.desktopSession().isPaused()) core.desktopSession().resume();
            else core.desktopSession().pause();
            refreshSessionControls();
        });
        microphoneButton = new Button("Enable microphone");
        microphoneButton.setId("btnMicrophone");
        microphoneButton.getStyleClass().add("hud-icon-button");
        microphoneButton.setOnAction(e -> toggleMicrophone());
        HBox sessionControls = new HBox(8, screenButton, pauseButton, microphoneButton);
        sessionControls.setAlignment(Pos.CENTER);

        HBox bottomBar = new HBox(10, commandPill, sessionControls);
        bottomBar.setAlignment(Pos.CENTER);
        bottomBar.setPadding(new Insets(10, 0, 0, 0));
        setBottom(bottomBar);

        sceneProperty().addListener((obs, oldScene, scene) -> {
            if (scene != null) {
                Window window = scene.getWindow();
                if (window != null) {
                    trackWindow(window);
                } else {
                    scene.windowProperty().addListener((o, a, w) -> { if (w != null) trackWindow(w); });
                }
            }
        });
        refreshSessionControls();

        // Wire reactive state, audio waveform, and hands-free turn subtitles
        core.addStateListener(st -> JarvisAsync.ui(() -> {
            visualizer.setAssistantState(st);
            String labelText = switch (st) {
                case IDLE -> "IDLE • SAY \"HELLO JARVIS\" OR PRESS SPACE";
                case SPEAKING, PROCESSING, EXECUTING -> st.label().toUpperCase() + " • PRESS SPACE TO INTERRUPT";
                default -> st.label().toUpperCase();
            };
            stateLabel.setText(labelText);
            refreshTelemetry();
        }));

        core.voice().addAudioLevelListener(rms -> JarvisAsync.ui(() -> visualizer.setAudioAmplitude(rms)));

        core.voice().addUtteranceStartedListener(utterance -> JarvisAsync.ui(() -> {
            userSubtitleLabel.setText("\"" + utterance + "\"");
            assistantSubtitleLabel.setText("Processing...");
        }));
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
                    if (!res.responseText().isBlank()) {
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
        refreshSessionControls();
    }

    private void toggleScreenSession() {
        if (core.desktopSession().isActive()) {
            core.cancelActiveTask();
            core.desktopSession().stop();
            refreshSessionControls();
            return;
        }
        Alert consent = new Alert(Alert.AlertType.CONFIRMATION,
                "JARVIS will inspect the default display for your requests using the local vision model. "
                + "Each desktop input requires confirmation. Do not show passwords or private windows. "
                + "Stop ends screen access.", ButtonType.OK, ButtonType.CANCEL);
        if (getScene() != null && getScene().getWindow() != null) {
            consent.initOwner(getScene().getWindow());
        }
        if (consent.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        screenButton.setDisable(true);
        long generation = sessionGeneration;
        JarvisAsync.run(() -> (String) core.desktopSession().start(), result -> {
            if (generation != sessionGeneration) core.desktopSession().stop();
            screenButton.setDisable(false);
            refreshSessionControls();
        }, error -> {
            screenButton.setDisable(false);
            assistantSubtitleLabel.setText("Screen session unavailable: " + error.getMessage());
        });
    }

    private void toggleMicrophone() {
        boolean enable = !core.voice().isAlwaysListeningEnabled();
        microphoneButton.setDisable(true);
        long generation = sessionGeneration;
        JarvisAsync.run(() -> core.voice().setAlwaysListening(enable, 0.55), result -> {
            if (generation != sessionGeneration) core.voice().setAlwaysListening(false, 0.55);
            microphoneButton.setDisable(false);
            refreshSessionControls();
        }, error -> {
            microphoneButton.setDisable(false);
            assistantSubtitleLabel.setText("Microphone: " + error.getMessage());
        });
    }

    private void stopAll() {
        sessionGeneration++;
        core.cancelActiveTask();
        core.desktopSession().stop();
        core.voice().setAlwaysListening(false, 0.55);
        refreshSessionControls();
    }

    private void refreshSessionControls() {
        boolean active = core.desktopSession().isActive();
        screenButton.setText(active ? "End screen session" : "Start screen session");
        pauseButton.setDisable(!active);
        pauseButton.setText(core.desktopSession().isPaused() ? "Resume screen" : "Pause screen");
        microphoneButton.setText(core.voice().isAlwaysListeningEnabled() ? "Disable microphone" : "Enable microphone");
    }

    private void trackWindow(Window window) {
        Runnable update = () -> {
            if (window.isShowing()) {
                core.desktopSession().setProtectedRegion(new Rectangle(
                        (int) window.getX(), (int) window.getY(),
                        (int) Math.ceil(window.getWidth()), (int) Math.ceil(window.getHeight())));
            } else {
                core.desktopSession().setProtectedRegion(null);
            }
        };
        window.showingProperty().addListener((o, a, b) -> update.run());
        window.xProperty().addListener((o, a, b) -> update.run());
        window.yProperty().addListener((o, a, b) -> update.run());
        window.widthProperty().addListener((o, a, b) -> update.run());
        window.heightProperty().addListener((o, a, b) -> update.run());
        update.run();
    }

    private void syncSubtitlesFromLatestTurn() {
        List<Message> msgs = core.conversationService().getMessages(core.ensureActiveConversation().id());
        int lastUserIdx = -1;
        for (int i = msgs.size() - 1; i >= 0; i--) {
            if ("USER".equalsIgnoreCase(msgs.get(i).role())) {
                lastUserIdx = i;
                break;
            }
        }
        if (lastUserIdx < 0) {
            return;
        }
        userSubtitleLabel.setText("\"" + trimForHud(msgs.get(lastUserIdx).content()) + "\"");
        for (int i = msgs.size() - 1; i > lastUserIdx; i--) {
            if ("ASSISTANT".equalsIgnoreCase(msgs.get(i).role())) {
                String reply = msgs.get(i).content();
                if (reply != null && !reply.isBlank()) {
                    assistantSubtitleLabel.setText(trimForHud(reply));
                }
                break;
            }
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
