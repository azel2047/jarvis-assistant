package com.jarvis.ui.views;

import com.jarvis.core.JarvisCore;
import com.jarvis.model.ConfigModels.VoiceSettings;
import com.jarvis.ui.JarvisAsync;
import com.jarvis.voice.TextToSpeechEngine;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.sql.SQLException;
import java.util.List;

/**
 * SCREEN 9 — VOICE LAB
 * Microphone selection, local openWakeWord configuration & sensitivity, whisper.cpp language selection,
 * Piper/native TTS voice, speaking speed/volume, live RMS microphone test, and voice preview.
 */
public class VoiceLabView extends BorderPane {

    private final JarvisCore core;
    private final ComboBox<String> micDeviceBox;
    private final TextField wakePhraseField;
    private final Slider wakeSensitivitySlider;
    private final CheckBox alwaysListeningCheck;
    private final ComboBox<String> sttLanguageBox;
    private final Spinner<Integer> recordDurationSpinner;
    private final ComboBox<String> ttsEngineBox;
    private final ComboBox<String> ttsVoiceBox;
    private final Slider ttsSpeedSlider;
    private final Slider ttsVolumeSlider;
    private final CheckBox retainAudioCheck;
    private final ProgressBar liveRmsMeter;
    private final TextArea voiceDiagnosticLog;

    public VoiceLabView(JarvisCore core) {
        this.core = core;
        setPadding(new Insets(18));

        Label header = new Label("VOICE INTELLIGENCE LAB");
        header.getStyleClass().add("screen-title");
        Label sub = new Label("Local openWakeWord activation, whisper.cpp speech recognition, neural/native TTS, and privacy controls");
        sub.getStyleClass().add("screen-subtitle");
        VBox topBox = new VBox(2, header, sub);
        BorderPane.setMargin(topBox, new Insets(0, 0, 14, 0));
        setTop(topBox);

        // Left: Microphone, Wake-Word & STT
        this.micDeviceBox = new ComboBox<>(FXCollections.observableArrayList(
                core.voice().microphone().listAvailableMicrophones()
        ));
        micDeviceBox.setId("micDeviceSelector");
        micDeviceBox.setValue(core.voice().microphone().selectedDeviceName());
        micDeviceBox.setMaxWidth(Double.MAX_VALUE);

        this.wakePhraseField = new TextField("Hey JARVIS");
        this.wakeSensitivitySlider = new Slider(0.15, 0.95, 0.65);
        wakeSensitivitySlider.setShowTickLabels(true);

        this.alwaysListeningCheck = new CheckBox("Enable Local Always-Listening Wake-Word (Zero Cloud Audio)");
        alwaysListeningCheck.setId("alwaysListeningCheck");
        alwaysListeningCheck.setSelected(core.voice().isAlwaysListeningEnabled());
        alwaysListeningCheck.setOnAction(e -> toggleAlwaysListening());

        this.sttLanguageBox = new ComboBox<>(FXCollections.observableArrayList("auto", "en", "id"));
        sttLanguageBox.setValue(core.voice().recognitionLanguage());

        this.recordDurationSpinner = new Spinner<>(3, 45, core.voice().maxRecordSeconds());

        this.liveRmsMeter = new ProgressBar(0.0);
        liveRmsMeter.setMaxWidth(Double.MAX_VALUE);

        Button btnTestMic = new Button("3s Microphone Level Test");
        btnTestMic.setId("btnTestMicrophone");
        btnTestMic.setOnAction(e -> runMicrophoneTest());

        this.retainAudioCheck = new CheckBox("Retain temporary audio recordings (Off by default for privacy)");
        retainAudioCheck.setSelected(core.voice().isRetainAudio());

        VBox inputCard = new VBox(9,
                new Label("MICROPHONE & WAKE-WORD (LOCAL)"),
                new Label("Input Device"), micDeviceBox,
                new Label("Wake Phrase"), wakePhraseField,
                new Label("Wake-Word Sensitivity"), wakeSensitivitySlider,
                alwaysListeningCheck,
                new Label("Speech Recognition Language (whisper.cpp)"), sttLanguageBox,
                new Label("Max Recording Duration (seconds)"), recordDurationSpinner,
                new Label("Live Microphone RMS Level"), liveRmsMeter,
                btnTestMic,
                retainAudioCheck
        );
        inputCard.getStyleClass().add("surface-panel");
        HBox.setHgrow(inputCard, Priority.ALWAYS);

        // Right: TTS Configuration & Preview
        List<String> engineIds = core.voice().tts().listEngines().stream().map(TextToSpeechEngine::engineId).toList();
        this.ttsEngineBox = new ComboBox<>();
        ttsEngineBox.getItems().add("auto");
        ttsEngineBox.getItems().addAll(engineIds);
        ttsEngineBox.setValue(core.voice().tts().preferredEngineId());

        this.ttsVoiceBox = new ComboBox<>();
        ttsVoiceBox.setEditable(true);
        refreshVoicesForSelectedEngine();
        ttsEngineBox.setOnAction(e -> refreshVoicesForSelectedEngine());

        this.ttsSpeedSlider = new Slider(0.5, 2.0, core.voice().tts().speed());
        ttsSpeedSlider.setShowTickLabels(true);

        this.ttsVolumeSlider = new Slider(0.0, 1.0, core.voice().tts().volume());
        ttsVolumeSlider.setShowTickLabels(true);

        TextField previewPhrase = new TextField("Good morning. All systems are operational. How may I assist you today?");
        Button btnPreviewVoice = new Button("Voice Preview");
        btnPreviewVoice.setId("btnVoicePreview");
        btnPreviewVoice.getStyleClass().add("primary-button");
        btnPreviewVoice.setOnAction(e -> {
            applyVoiceSettingsInMemory();
            core.voice().speakResponseAsync(previewPhrase.getText());
        });

        Button btnStopVoice = new Button("Stop Speaking");
        btnStopVoice.getStyleClass().add("danger-button");
        btnStopVoice.setOnAction(e -> core.voice().interruptSpeaking());

        Button btnSaveVoiceSettings = new Button("Save Voice Settings to PostgreSQL");
        btnSaveVoiceSettings.setId("btnSaveVoiceSettings");
        btnSaveVoiceSettings.getStyleClass().add("primary-button");
        btnSaveVoiceSettings.setOnAction(e -> persistVoiceSettings());

        this.voiceDiagnosticLog = new TextArea();
        voiceDiagnosticLog.setEditable(false);
        voiceDiagnosticLog.setWrapText(true);
        voiceDiagnosticLog.setPrefRowCount(6);

        VBox outputCard = new VBox(9,
                new Label("TEXT-TO-SPEECH & VOICE SYNTHESIS"),
                new Label("TTS Adapter"), ttsEngineBox,
                new Label("Voice Profile"), ttsVoiceBox,
                new Label("Speaking Speed"), ttsSpeedSlider,
                new Label("Output Volume"), ttsVolumeSlider,
                new Label("Preview Phrase"), previewPhrase,
                new HBox(8, btnPreviewVoice, btnStopVoice),
                btnSaveVoiceSettings,
                new Label("VOICE SUBSYSTEM STATUS"),
                voiceDiagnosticLog
        );
        outputCard.getStyleClass().add("surface-panel");
        HBox.setHgrow(outputCard, Priority.ALWAYS);

        setCenter(new HBox(16, inputCard, outputCard));

        core.voice().addAudioLevelListener(rms -> JarvisAsync.ui(() -> liveRmsMeter.setProgress(rms)));
        refreshDiagnostics();
    }

    private void refreshVoicesForSelectedEngine() {
        String selectedId = ttsEngineBox != null ? ttsEngineBox.getValue() : "auto";
        TextToSpeechEngine target = null;
        if (selectedId != null && !"auto".equalsIgnoreCase(selectedId)) {
            target = core.voice().tts().listEngines().stream()
                    .filter(e -> selectedId.equalsIgnoreCase(e.engineId()))
                    .findFirst()
                    .orElse(null);
        }
        if (target == null) {
            target = core.voice().tts().selectActiveEngine();
        }
        ttsVoiceBox.getItems().clear();
        ttsVoiceBox.getItems().add("default");
        if (target != null) {
            ttsVoiceBox.getItems().addAll(target.listVoices());
        }
        ttsVoiceBox.setValue(core.voice().tts().voice());
    }

    private void applyVoiceSettingsInMemory() {
        core.voice().microphone().setSelectedDeviceName(micDeviceBox.getValue());
        core.voice().wakeWord().setWakePhrase(wakePhraseField.getText());
        core.voice().wakeWord().setSensitivity(wakeSensitivitySlider.getValue());
        core.voice().setRecognitionLanguage(sttLanguageBox.getValue());
        core.voice().setMaxRecordSeconds(recordDurationSpinner.getValue());
        core.voice().setRetainAudio(retainAudioCheck.isSelected());
        core.voice().tts().setPreferredEngineId(ttsEngineBox.getValue());
        core.voice().tts().setVoice(ttsVoiceBox.getValue() != null ? ttsVoiceBox.getValue() : "default");
        core.voice().tts().setSpeed(ttsSpeedSlider.getValue());
        core.voice().tts().setVolume(ttsVolumeSlider.getValue());
    }

    private void toggleAlwaysListening() {
        applyVoiceSettingsInMemory();
        boolean enable = alwaysListeningCheck.isSelected();
        JarvisAsync.run(
                () -> core.voice().setAlwaysListening(enable, wakeSensitivitySlider.getValue()),
                ok -> {
                    if (!ok && enable) {
                        alwaysListeningCheck.setSelected(false);
                    }
                    refreshDiagnostics();
                },
                err -> voiceDiagnosticLog.setText("Wake-word toggle error: " + err.getMessage())
        );
    }

    private void runMicrophoneTest() {
        applyVoiceSettingsInMemory();
        voiceDiagnosticLog.setText("Capturing 3 seconds of local microphone audio to test signal RMS...");
        JarvisAsync.run(
                () -> {
                    var res = core.voice().microphone().recordUtteranceToTempWav(3, rms ->
                            JarvisAsync.ui(() -> liveRmsMeter.setProgress(rms)));
                    core.voice().microphone().cleanupEphemeralAudio(res.wavPath(), false);
                    return res;
                },
                res -> voiceDiagnosticLog.setText("Microphone Test Result: " + res.statusMessage()
                        + String.format(" | Peak RMS=%.4f", res.peakRms())),
                err -> voiceDiagnosticLog.setText("Microphone test failed: " + err.getMessage())
        );
    }

    private void persistVoiceSettings() {
        applyVoiceSettingsInMemory();
        VoiceSettings vs = new VoiceSettings(
                0L,
                core.activeUserId(),
                wakePhraseField.getText().trim(),
                wakeSensitivitySlider.getValue(),
                alwaysListeningCheck.isSelected(),
                sttLanguageBox.getValue(),
                recordDurationSpinner.getValue(),
                ttsEngineBox.getValue(),
                ttsVoiceBox.getValue() == null ? "default" : ttsVoiceBox.getValue(),
                ttsSpeedSlider.getValue(),
                ttsVolumeSlider.getValue(),
                retainAudioCheck.isSelected()
        );
        String selectedVoice = ttsVoiceBox.getValue() == null ? "default" : ttsVoiceBox.getValue();
        core.config().setProperty("jarvis.voice.wakePhrase", wakePhraseField.getText().trim());
        core.config().setProperty("jarvis.voice.wakeSensitivity", String.valueOf(wakeSensitivitySlider.getValue()));
        core.config().setProperty("jarvis.voice.alwaysListening", String.valueOf(alwaysListeningCheck.isSelected()));
        core.config().setProperty("jarvis.voice.language", sttLanguageBox.getValue());
        core.config().setProperty("jarvis.voice.maxRecordSeconds", String.valueOf(recordDurationSpinner.getValue()));
        core.config().setProperty("jarvis.voice.ttsEngine", ttsEngineBox.getValue());
        core.config().setProperty("jarvis.voice.ttsVoice", selectedVoice);
        core.config().setProperty("jarvis.voice.ttsSpeed", String.valueOf(ttsSpeedSlider.getValue()));
        core.config().setProperty("jarvis.voice.ttsVolume", String.valueOf(ttsVolumeSlider.getValue()));
        core.config().setProperty("jarvis.voice.retainAudio", String.valueOf(retainAudioCheck.isSelected()));
        core.config().saveUserConfig();

        try {
            core.settingsDao().saveVoiceSettings(vs);
            voiceDiagnosticLog.setText("Saved voice configuration to ~/.jarvis/config/jarvis.properties and PostgreSQL.");
        } catch (SQLException e) {
            voiceDiagnosticLog.setText("Saved voice settings to ~/.jarvis/config/jarvis.properties (DB note: " + e.getMessage() + ")");
        }
    }

    private void refreshDiagnostics() {
        TextToSpeechEngine activeTts = core.voice().tts().selectActiveEngine();
        String ttsStatus = activeTts != null ? activeTts.displayName() + " (Available)" : "No TTS binary detected";
        boolean micHw = core.voice().microphone().isHardwareMicrophoneAvailable();
        voiceDiagnosticLog.setText(
                "• Hardware Microphone Line Available: " + micHw + " (" + core.voice().microphone().deviceStatusMessage() + ")\n"
                        + "• Speech-to-Text: " + core.voice().stt().statusSummary() + "\n"
                        + "• Active Text-to-Speech: " + ttsStatus + "\n"
                        + "• Audio Privacy: Zero continuous cloud streaming; retainAudio=" + core.voice().isRetainAudio()
        );
    }
}
