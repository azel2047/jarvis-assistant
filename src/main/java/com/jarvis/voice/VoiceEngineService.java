package com.jarvis.voice;

import com.jarvis.model.VoicePipelineState;
import com.jarvis.voice.MicrophoneService.CaptureSessionResult;
import com.jarvis.voice.SpeechToTextEngine.TranscriptionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;

/**
 * Persistent Voice Intelligence orchestrator implementing the full voice pipeline:
 * IDLE -> WAKE_WORD_DETECTED -> LISTENING -> SPEECH_RECOGNITION -> INTENT_PROCESSING ->
 * AI_REASONING -> TOOL_EXECUTION -> RESPONSE_GENERATION -> TEXT_TO_SPEECH -> IDLE
 *
 * Guarantees local-only wake-word privacy, no continuous cloud audio streaming,
 * zero audio retention by default, and instant speech interruption (barge-in).
 */
public class VoiceEngineService implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(VoiceEngineService.class);

    private final MicrophoneService microphoneService;
    private final WakeWordDetector wakeWordDetector;
    private final SpeechToTextEngine sttEngine;
    private final TTSRegistry ttsRegistry;
    private final VoiceSidecarClient sidecarClient;

    private final ExecutorService voiceExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "jarvis-voice-pipeline");
        t.setDaemon(true);
        return t;
    });

    private volatile VoicePipelineState pipelineState = VoicePipelineState.IDLE;
    private volatile String recognitionLanguage = "auto";
    private volatile int maxRecordSeconds = 10;
    private volatile boolean retainAudio = false;
    private volatile boolean alwaysListeningEnabled = false;
    private volatile boolean bargeInEnabled = true;

    private final List<Consumer<VoicePipelineState>> stateListeners = new CopyOnWriteArrayList<>();
    private final List<DoubleConsumer> audioLevelListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<String>> deviceRecoveryListeners = new CopyOnWriteArrayList<>();
    private volatile Consumer<String> recognizedUtteranceHandler;

    public VoiceEngineService(MicrophoneService microphoneService,
                              WakeWordDetector wakeWordDetector,
                              SpeechToTextEngine sttEngine,
                              TTSRegistry ttsRegistry,
                              VoiceSidecarClient sidecarClient) {
        this.microphoneService = microphoneService;
        this.wakeWordDetector = wakeWordDetector;
        this.sttEngine = sttEngine;
        this.ttsRegistry = ttsRegistry;
        this.sidecarClient = sidecarClient;

        this.microphoneService.startDeviceWatchdog(statusMsg -> {
            for (Consumer<String> listener : deviceRecoveryListeners) {
                try {
                    listener.accept(statusMsg);
                } catch (Exception ignored) {
                }
            }
            // Automatically re-arm wake-word listener after microphone reconnection
            if (alwaysListeningEnabled && statusMsg.startsWith("Recovered")) {
                wakeWordDetector.startListening(
                        microphoneService.selectedDeviceName(),
                        wakeWordDetector.status().sensitivity(),
                        score -> interruptAndListenAsync()
                );
            }
        });
    }

    public VoicePipelineState currentState() {
        return pipelineState;
    }

    public void addDeviceRecoveryListener(Consumer<String> listener) {
        deviceRecoveryListeners.add(listener);
    }

    public void addStateListener(Consumer<VoicePipelineState> listener) {
        stateListeners.add(listener);
    }

    public void addAudioLevelListener(DoubleConsumer listener) {
        audioLevelListeners.add(listener);
    }

    public void setRecognizedUtteranceHandler(Consumer<String> handler) {
        this.recognizedUtteranceHandler = handler;
    }

    public void transitionState(VoicePipelineState nextState) {
        this.pipelineState = nextState;
        for (Consumer<VoicePipelineState> l : stateListeners) {
            try {
                l.accept(nextState);
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Enables or disables local wake-word monitoring ("Hey JARVIS").
     * Never records continuously to cloud services.
     */
    public boolean setAlwaysListening(boolean enabled, double sensitivity) {
        this.alwaysListeningEnabled = enabled;
        if (!enabled) {
            wakeWordDetector.stopListening();
            if (pipelineState == VoicePipelineState.LISTENING) {
                microphoneService.stopCurrentCapture();
            }
            return true;
        }
        return wakeWordDetector.startListening(microphoneService.selectedDeviceName(), sensitivity, score -> {
            log.info("Local wake word detected (score={})", score);
            interruptAndListenAsync();
        });
    }

    /**
     * Interrupts any active TTS playback immediately and starts listening for a new spoken command.
     */
    public void interruptAndListenAsync() {
        if (ttsRegistry.isSpeaking() || pipelineState == VoicePipelineState.TEXT_TO_SPEECH) {
            log.info("User barge-in interruption triggered: stopping TTS playback");
            ttsRegistry.stopAllSpeaking();
        }
        voiceExecutor.submit(() -> {
            transitionState(VoicePipelineState.WAKE_WORD_DETECTED);
            captureAndTranscribeOnce();
        });
    }

    public TranscriptionResult captureAndTranscribeOnce() {
        if (ttsRegistry.isSpeaking()) {
            ttsRegistry.stopAllSpeaking();
        }
        transitionState(VoicePipelineState.LISTENING);
        CaptureSessionResult capture = microphoneService.recordUtteranceToTempWav(maxRecordSeconds, this::broadcastAudioLevel);
        if (!capture.success() || capture.wavPath() == null) {
            transitionState(VoicePipelineState.IDLE);
            return new TranscriptionResult(false, "", recognitionLanguage, capture.statusMessage());
        }

        try {
            transitionState(VoicePipelineState.SPEECH_RECOGNITION);
            TranscriptionResult result = sttEngine.transcribe(capture.wavPath(), recognitionLanguage);
            if (result.success() && !result.text().isBlank()) {
                transitionState(VoicePipelineState.INTENT_PROCESSING);
                Consumer<String> handler = this.recognizedUtteranceHandler;
                if (handler != null) {
                    handler.accept(result.text());
                }
            } else {
                transitionState(VoicePipelineState.IDLE);
            }
            return result;
        } finally {
            microphoneService.cleanupEphemeralAudio(capture.wavPath(), retainAudio);
        }
    }

    public void speakResponseAsync(String spokenText) {
        if (spokenText == null || spokenText.isBlank()) {
            transitionState(VoicePipelineState.IDLE);
            return;
        }
        voiceExecutor.submit(() -> {
            transitionState(VoicePipelineState.TEXT_TO_SPEECH);
            try {
                ttsRegistry.speakStreamingSentences(spokenText, () -> {
                    broadcastAudioLevel(0.45);
                    if (bargeInEnabled && !alwaysListeningEnabled && microphoneService.pollBargeInSpeechDetected(0.08)) {
                        log.info("Acoustic barge-in detected between TTS chunks — interrupting playback");
                        interruptAndListenAsync();
                    }
                });
            } finally {
                broadcastAudioLevel(0.0);
                if (pipelineState == VoicePipelineState.TEXT_TO_SPEECH) {
                    transitionState(VoicePipelineState.IDLE);
                }
            }
        });
    }

    public void interruptSpeaking() {
        ttsRegistry.stopAllSpeaking();
        microphoneService.stopCurrentCapture();
        broadcastAudioLevel(0.0);
        transitionState(VoicePipelineState.IDLE);
    }

    private void broadcastAudioLevel(double rms) {
        for (DoubleConsumer listener : audioLevelListeners) {
            try {
                listener.accept(rms);
            } catch (Exception ignored) {
            }
        }
    }

    public VoicePipelineState pipelineState() {
        return pipelineState;
    }

    public MicrophoneService microphone() {
        return microphoneService;
    }

    public WakeWordDetector wakeWord() {
        return wakeWordDetector;
    }

    public SpeechToTextEngine stt() {
        return sttEngine;
    }

    public TTSRegistry tts() {
        return ttsRegistry;
    }

    public String recognitionLanguage() {
        return recognitionLanguage;
    }

    public void setRecognitionLanguage(String recognitionLanguage) {
        if (recognitionLanguage != null && !recognitionLanguage.isBlank()) {
            this.recognitionLanguage = recognitionLanguage;
        }
    }

    public int maxRecordSeconds() {
        return maxRecordSeconds;
    }

    public void setMaxRecordSeconds(int maxRecordSeconds) {
        this.maxRecordSeconds = Math.max(2, Math.min(60, maxRecordSeconds));
    }

    public boolean isRetainAudio() {
        return retainAudio;
    }

    public void setRetainAudio(boolean retainAudio) {
        this.retainAudio = retainAudio;
    }

    public boolean isAlwaysListeningEnabled() {
        return alwaysListeningEnabled;
    }

    public boolean isBargeInEnabled() {
        return bargeInEnabled;
    }

    public void setBargeInEnabled(boolean bargeInEnabled) {
        this.bargeInEnabled = bargeInEnabled;
    }

    @Override
    public void close() {
        wakeWordDetector.stopListening();
        ttsRegistry.stopAllSpeaking();
        microphoneService.close();
        voiceExecutor.shutdownNow();
        if (sidecarClient != null) {
            sidecarClient.close();
        }
    }
}
