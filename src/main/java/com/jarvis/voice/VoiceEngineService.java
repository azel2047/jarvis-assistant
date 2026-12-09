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
    private final List<Runnable> turnCompletedListeners = new CopyOnWriteArrayList<>();
    private volatile Consumer<String> recognizedUtteranceHandler;
    private volatile Thread handsFreeThread;
    private final java.util.concurrent.atomic.AtomicInteger handsFreeGeneration = new java.util.concurrent.atomic.AtomicInteger(0);

    // Matches "Jarvis" plus common Indonesian/English SpeechRecognition phonetic variants ("Jarfis", "Javis", "Hello Service", etc.)
    private static final java.util.regex.Pattern WAKE_PHRASE_PATTERN = java.util.regex.Pattern.compile(
            "(?i)(?:\\b(?:(?:hey|hi|hello|halo|hai|ok|okay|hei)\\s+)?(?:jarvis|jarfis|javis|jarbis|jarves|jarvi|charvis|darvis)\\b"
                    + "|\\b(?:hey|hi|hello|halo|hai|hei|ok|okay)\\s+(?:service|servis|travis|davis|jafis)\\b)"
    );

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
                setAlwaysListening(true, wakeWordDetector.status().sensitivity());
            }
        });
    }

    public VoicePipelineState currentState() {
        return pipelineState;
    }

    public void addDeviceRecoveryListener(Consumer<String> listener) {
        deviceRecoveryListeners.add(listener);
    }

    public void addTurnCompletedListener(Runnable listener) {
        turnCompletedListeners.add(listener);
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
     * Enables or disables hands-free wake-word monitoring ("Hello JARVIS" / "Hey JARVIS").
     * Uses openWakeWord sidecar when installed, otherwise falls back to local energy-gated VAD + STT wake detection.
     * Never streams continuous audio to cloud services while silent.
     */
    public synchronized boolean setAlwaysListening(boolean enabled, double sensitivity) {
        this.alwaysListeningEnabled = enabled;
        int gen = handsFreeGeneration.incrementAndGet();
        if (!enabled) {
            wakeWordDetector.stopListening();
            microphoneService.stopCurrentCapture();
            Thread t = this.handsFreeThread;
            if (t != null) {
                t.interrupt();
                this.handsFreeThread = null;
            }
            transitionState(VoicePipelineState.IDLE);
            return true;
        }
        boolean sidecarStarted = wakeWordDetector.startListening(microphoneService.selectedDeviceName(), sensitivity, score -> {
            log.info("Local openWakeWord detected (score={})", score);
            interruptAndListenAsync();
        });
        if (sidecarStarted) {
            transitionState(VoicePipelineState.IDLE);
            return true;
        }
        if (!microphoneService.isHardwareMicrophoneAvailable()) {
            this.alwaysListeningEnabled = false;
            return false;
        }
        startBuiltInWakeWordLoop(sensitivity, gen);
        transitionState(VoicePipelineState.IDLE);
        return true;
    }

    private void startBuiltInWakeWordLoop(double sensitivity, int myGen) {
        Thread existing = this.handsFreeThread;
        if (existing != null && existing.isAlive()) {
            microphoneService.stopCurrentCapture();
            existing.interrupt();
        }
        // Higher sensitivity (0.1..0.95) -> lower RMS speech threshold (0.045 down to 0.015)
        double clampedSens = Math.max(0.1, Math.min(0.95, sensitivity));
        double rmsThreshold = 0.048 - (clampedSens * 0.032);

        Thread loop = new Thread(() -> {
            log.info("Built-in Hands-Free Wake-Word Guard started (gen={}, threshold={})", myGen, String.format("%.3f", rmsThreshold));
            while (alwaysListeningEnabled && handsFreeGeneration.get() == myGen && !Thread.currentThread().isInterrupted()) {
                try {
                    if (microphoneService.isMuted() || microphoneService.isPaused()
                            || ttsRegistry.isSpeaking()
                            || pipelineState == VoicePipelineState.TEXT_TO_SPEECH
                            || pipelineState == VoicePipelineState.AI_REASONING) {
                        Thread.sleep(250);
                        continue;
                    }

                    CaptureSessionResult cap = microphoneService.waitForSpeechAndCaptureToTempWav(
                            7, rmsThreshold, () -> alwaysListeningEnabled && handsFreeGeneration.get() == myGen, this::broadcastAudioLevel
                    );
                    if (!alwaysListeningEnabled || handsFreeGeneration.get() != myGen) {
                        break;
                    }
                    if (!cap.success() || cap.wavPath() == null) {
                        Thread.sleep(150);
                        continue;
                    }

                    TranscriptionResult tr;
                    try {
                        transitionState(VoicePipelineState.SPEECH_RECOGNITION);
                        tr = sttEngine.transcribe(cap.wavPath(), recognitionLanguage);
                    } finally {
                        microphoneService.cleanupEphemeralAudio(cap.wavPath(), retainAudio);
                    }

                    if (!tr.success() || tr.text() == null || tr.text().isBlank()) {
                        transitionState(VoicePipelineState.IDLE);
                        continue;
                    }

                    String heard = tr.text().trim();
                    var matcher = WAKE_PHRASE_PATTERN.matcher(heard);
                    if (!matcher.find()) {
                        log.info("Hands-free ignored non-wake speech: '{}'", heard);
                        transitionState(VoicePipelineState.IDLE);
                        continue;
                    }

                    log.info("Hands-free wake phrase detected in: '{}'", heard);
                    transitionState(VoicePipelineState.WAKE_WORD_DETECTED);

                    String afterWake = heard.substring(matcher.end()).replaceFirst("^[,:;.!?\\s]+", "").trim();
                    if (!afterWake.isBlank()) {
                        // Single-shot: user spoke wake word + command together ("Hello Jarvis open YouTube")
                        dispatchRecognizedUtterance(afterWake);
                    } else {
                        // Two-step: user only said "Hello Jarvis" -> acknowledge and immediately listen for command
                        transitionState(VoicePipelineState.TEXT_TO_SPEECH);
                        ttsRegistry.speakStreamingSentences("Yes?", () -> broadcastAudioLevel(0.35));
                        broadcastAudioLevel(0.0);
                        captureAndTranscribeOnce();
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    log.warn("Hands-free wake loop recovered from error: {}", e.getMessage());
                    transitionState(VoicePipelineState.IDLE);
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            log.info("Built-in Hands-Free Wake-Word Guard stopped (gen={}).", myGen);
        }, "jarvis-handsfree-wake-" + myGen);
        loop.setDaemon(true);
        this.handsFreeThread = loop;
        loop.start();
    }

    private void dispatchRecognizedUtterance(String utterance) {
        transitionState(VoicePipelineState.INTENT_PROCESSING);
        Consumer<String> handler = this.recognizedUtteranceHandler;
        if (handler != null) {
            handler.accept(utterance);
        }
        for (Runnable r : turnCompletedListeners) {
            try {
                r.run();
            } catch (Exception ignored) {
            }
        }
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
                dispatchRecognizedUtterance(result.text());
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
