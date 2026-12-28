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
    private final List<Consumer<String>> utteranceStartedListeners = new CopyOnWriteArrayList<>();
    private volatile Consumer<String> recognizedUtteranceHandler;
    private volatile Runnable bargeInCancelHandler;
    private volatile SpeechToTextEngine cloudSttEngine;
    private static final double CLOUD_STT_NEAR_FIELD_RMS = 0.055;
    private volatile Thread handsFreeThread;
    private volatile long lastTtsCompletedAtMs = 0L;
    private volatile long followUpWindowUntilMs = 0L;
    private static final long POST_TTS_COOLDOWN_MS = 900L;
    private static final long FOLLOW_UP_WINDOW_MS = 30_000L;
    private static final double DIRECTED_NEAR_FIELD_RMS = 0.055;
    private static final double FOLLOW_UP_NEAR_FIELD_RMS = 0.048;
    private static final double TTS_BARGE_IN_RMS = 0.18;
    private static final double THINKING_BARGE_IN_RMS = 0.065;
    private final java.util.concurrent.atomic.AtomicInteger handsFreeGeneration = new java.util.concurrent.atomic.AtomicInteger(0);
    private final java.util.concurrent.atomic.AtomicBoolean singleCaptureInFlight = new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final java.util.regex.Pattern DIRECTED_QUESTION_PATTERN = java.util.regex.Pattern.compile(
            "(?i)^(?:tolong\\s+|coba\\s+|please\\s+)?"
                    + "(?:apa(?:kah)?\\s+(?:itu|bedanya|artinya|fungsi(?:nya)?|maksud(?:nya)?|kabar|cuaca|perbedaan|yang\\s+dimaksud)"
                    + "|jelas(?:kan|in)\\b"
                    + "|(?:gimana|bagaimana)\\s+(?:cara|kalau|kalo|buat|bikin|kerja)"
                    + "|(?:kenapa|mengapa)\\s+\\w+"
                    + "|siapa(?:kah)?\\s+(?:itu|yang)\\b"
                    + "|berapa\\s+(?:jam|cpu|ram|suhu|persen|penggunaan)\\b"
                    + "|jam\\s+berapa\\b"
                    + "|what(?:'s|\\s+is|\\s+are)\\s+\\w+"
                    + "|how\\s+(?:do|does|to|can)\\s+\\w+"
                    + "|why\\s+(?:is|are|does|do)\\s+\\w+"
                    + "|explain\\s+\\w+"
                    + "|tell\\s+me\\s+\\w+)"
    );

    private static final java.util.regex.Pattern DIRECTED_COMMAND_PATTERN = java.util.regex.Pattern.compile(
            "(?i)^(?:tolong\\s+|coba\\s+|please\\s+)?"
                    + "(?:(?:buka|open|launch|jalankan)\\s+(?:google\\s+chrome|chrome|krom|krome|whatsapp|wa|wasap|spotify|spotifai|safari|discord|diskord|terminal|vs\\s*code|vskod|visual\\s+studio|intellij|firefox|youtube|yt|gmail|github|chatgpt|instagram|tiktok|netflix|folder\\s+\\w+|downloads)"
                    + "|(?:kirim(?:kan)?\\s+(?:pesan|wa|whatsapp)|chat\\s+(?:wa|whatsapp)|wa\\s+ke)\\b"
                    + "|kirim(?:kan)?\\s+(?:(?:pesan|wa|whatsapp|chat)\\s+)?ke\\s+\\w+"
                    + "|(?:putar|play|pause|jeda|hentikan|stop|next|skip)\\s+(?:musik|music|lagu|song|track|spotify)\\b"
                    + "|(?:lagu\\s+(?:berikutnya|sebelumnya)|atur\\s+volume|set\\s+volume|screenshot|tangkap\\s+layar|ss\\s+layar|rekam\\s+layar|record\\s+layar|screen\\s+record|stop\\s+rekaman|hentikan\\s+rekaman|stop\\s+record|analisis\\s+layar|cari\\s+file|buat\\s+pengingat|remind\\s+me|reset\\s+sesi|mulai\\s+sesi\\s+baru|hapus\\s+konteks|bersihkan\\s+konteks|clear\\s+context|new\\s+session)\\b)"
    );

    private static final java.util.regex.Pattern STOP_ONLY_PATTERN = java.util.regex.Pattern.compile(
            "(?i)^(?:stop|diam|berhenti|cukup|batal|cancel|udah|sudah|tunggu|bentar)(?:\\s+(?:jarvis|dulu|ya|dong|aja))?[.!?\\s]*$"
    );

    public static boolean isStopOnlyCommand(String text) {
        return text != null && STOP_ONLY_PATTERN.matcher(text.trim()).matches();
    }

    /**
     * Allows direct questions and clear desktop commands without saying "Halo Jarvis",
     * while rejecting distant/ambient background chatter via both near-field RMS and strict intent prefixes.
     */
    public static boolean isDirectedUtterance(String heard, double peakRms) {
        if (heard == null || heard.isBlank() || peakRms < DIRECTED_NEAR_FIELD_RMS) {
            return false;
        }
        String trimmed = heard.trim();
        return DIRECTED_QUESTION_PATTERN.matcher(trimmed).find()
                || DIRECTED_COMMAND_PATTERN.matcher(trimmed).find();
    }

    // Matches "Jarvis" plus common Indonesian/English Whisper phonetic variants ("Jar-Pis", "Jarrvis", "Jervis", "Yarvis", "Darbis", etc.)
    private static final java.util.regex.Pattern WAKE_PHRASE_PATTERN = java.util.regex.Pattern.compile(
            "(?i)(?:\\b(?:(?:hey|hi|hello|halo|hai|ok|okay|hei|oy|woy|duy|yo|alah|adah)\\s+)?(?:jar+[-\\s]?(?:vis|fis|bis|ves|pis|pies|pes|be|vi)|jer+vis|yar+vis|javis|charvis|darvis|darbis|darpis|terbis)\\b"
                    + "|\\b(?:hey|hi|hello|halo|hai|hei|ok|okay)\\s+(?:service|servis|travis|davis|jafis)\\b)"
    );
    private static final java.util.regex.Pattern LEADING_WAKE_PREFIX_PATTERN = java.util.regex.Pattern.compile(
            "(?i)^[,:;.!?\\-\\s]*(?:(?:hey|hi|hello|halo|hai|ok|okay|hei|oy|woy|duy|yo|alah|adah|ya)\\s+)*"
                    + "(?:(?:jar+[-\\s]?(?:vis|fis|bis|ves|pis|pies|pes|be|vi)|jer+vis|yar+vis|javis|charvis|darvis|darbis|darpis|terbis)"
                    + "|(?:hey|hi|hello|halo|hai|hei|ok|okay)\\s+(?:service|servis|travis|davis|jafis))[,:;.!?\\-\\s]*"
    );

    /**
     * Extracts the spoken command after a wake phrase, stripping repeated wake calls
     * (e.g. "Halo Jarvis. Halo Jarvis." or "Halo Jarvis! Jarvis!" -> Optional.of("")).
     * Returns Optional.empty() when no wake phrase is present.
     */
    public static java.util.Optional<String> extractCommandAfterWake(String heard) {
        if (heard == null || heard.isBlank()) {
            return java.util.Optional.empty();
        }
        var matcher = WAKE_PHRASE_PATTERN.matcher(heard);
        if (!matcher.find()) {
            return java.util.Optional.empty();
        }
        String remainder = heard.substring(matcher.end()).replaceFirst("^[,:;.!?\\-\\s]+", "").trim();
        while (!remainder.isEmpty()) {
            var repeat = LEADING_WAKE_PREFIX_PATTERN.matcher(remainder);
            if (repeat.find() && repeat.end() > 0) {
                remainder = remainder.substring(repeat.end()).trim();
            } else {
                break;
            }
        }
        remainder = remainder.replaceFirst("^[,:;.!?\\-\\s]+", "").trim();
        return java.util.Optional.of(remainder);
    }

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

    public void addUtteranceStartedListener(Consumer<String> listener) {
        utteranceStartedListeners.add(listener);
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

    public void setBargeInCancelHandler(Runnable handler) {
        this.bargeInCancelHandler = handler;
    }

    /**
     * Optional cloud STT used only for near-field speech that already passed the local VAD/RMS gate.
     * Local whisper.cpp stays the always-on first stage and the offline fallback.
     */
    public void setCloudSttEngine(SpeechToTextEngine cloudStt) {
        this.cloudSttEngine = cloudStt;
    }

    private TranscriptionResult transcribeWithCloudFirst(java.nio.file.Path wav, double peakRms, boolean forceCloud) {
        SpeechToTextEngine cloud = this.cloudSttEngine;
        if (cloud != null && (forceCloud || peakRms >= CLOUD_STT_NEAR_FIELD_RMS) && cloud.isReady()) {
            TranscriptionResult res = cloud.transcribe(wav, recognitionLanguage);
            if (res.success()) {
                return res;
            }
        }
        return sttEngine.transcribe(wav, recognitionLanguage);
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
                    if (microphoneService.isMuted() || microphoneService.isPaused() || singleCaptureInFlight.get()) {
                        Thread.sleep(200);
                        continue;
                    }

                    boolean isSpeakingNow = ttsRegistry.isSpeaking() || pipelineState == VoicePipelineState.TEXT_TO_SPEECH;
                    boolean isWorkingNow = pipelineState == VoicePipelineState.AI_REASONING
                            || pipelineState == VoicePipelineState.TOOL_EXECUTION
                            || pipelineState == VoicePipelineState.RESPONSE_GENERATION;

                    if (isSpeakingNow || isWorkingNow) {
                        if (bargeInEnabled) {
                            double bargeGate = isSpeakingNow ? TTS_BARGE_IN_RMS : THINKING_BARGE_IN_RMS;
                            int requiredFrames = isSpeakingNow ? 4 : 3;
                            boolean interruptedByUser = microphoneService.pollSustainedSpeech(
                                    bargeGate, requiredFrames,
                                    () -> alwaysListeningEnabled && handsFreeGeneration.get() == myGen
                            );
                            if (interruptedByUser && alwaysListeningEnabled && handsFreeGeneration.get() == myGen) {
                                log.info("Hands-free barge-in triggered during {} (gate={})", pipelineState, bargeGate);
                                triggerBargeInCancel();
                                TranscriptionResult bargeRes = captureAndTranscribeOnce();
                                if (!bargeRes.success() || bargeRes.text() == null || bargeRes.text().isBlank()) {
                                    followUpWindowUntilMs = System.currentTimeMillis() + FOLLOW_UP_WINDOW_MS;
                                }
                                continue;
                            }
                        } else {
                            Thread.sleep(200);
                        }
                        continue;
                    }

                    if ((System.currentTimeMillis() - lastTtsCompletedAtMs) < POST_TTS_COOLDOWN_MS) {
                        Thread.sleep(150);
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
                        boolean localIsPlainWakeCall = tr.success() && tr.text() != null
                                && extractCommandAfterWake(tr.text()).map(String::isBlank).orElse(false);
                        // Only near-field speech (peak RMS gate) is refined by cloud STT; far/ambient audio stays local-only.
                        if (!localIsPlainWakeCall && cap.peakRms() >= CLOUD_STT_NEAR_FIELD_RMS) {
                            SpeechToTextEngine cloud = this.cloudSttEngine;
                            if (cloud != null && cloud.isReady()) {
                                TranscriptionResult cloudRes = cloud.transcribe(cap.wavPath(), recognitionLanguage);
                                if (cloudRes.success()) {
                                    tr = cloudRes;
                                }
                            }
                        }
                    } finally {
                        microphoneService.cleanupEphemeralAudio(cap.wavPath(), retainAudio);
                    }

                    if (!tr.success() || tr.text() == null || tr.text().isBlank()) {
                        transitionState(VoicePipelineState.IDLE);
                        continue;
                    }

                    String heard = tr.text().trim();
                    if (isStopOnlyCommand(heard)) {
                        log.info("Hands-free stop command received: '{}'", heard);
                        triggerBargeInCancel();
                        transitionState(VoicePipelineState.IDLE);
                        continue;
                    }

                    java.util.Optional<String> extracted = extractCommandAfterWake(heard);
                    if (extracted.isEmpty()) {
                        boolean inFollowUp = System.currentTimeMillis() <= followUpWindowUntilMs
                                && cap.peakRms() >= FOLLOW_UP_NEAR_FIELD_RMS
                                && heard.split("\\s+").length >= 2;
                        if (inFollowUp) {
                            log.info("Hands-free 30s follow-up window accepted utterance: '{}'", heard);
                            dispatchRecognizedUtterance(heard);
                            continue;
                        }
                        if (isDirectedUtterance(heard, cap.peakRms())) {
                            log.info("Hands-free direct question/command accepted without wake word (rms={}): '{}'",
                                    String.format("%.3f", cap.peakRms()), heard);
                            dispatchRecognizedUtterance(heard);
                            continue;
                        }
                        log.info("Hands-free ignored ambient speech (rms={}): '{}'",
                                String.format("%.3f", cap.peakRms()), heard);
                        transitionState(VoicePipelineState.IDLE);
                        continue;
                    }

                    log.info("Hands-free wake phrase detected in: '{}'", heard);
                    transitionState(VoicePipelineState.WAKE_WORD_DETECTED);

                    String afterWake = extracted.get();
                    if (!afterWake.isBlank()) {
                        // Single-shot: user spoke wake word + command together ("Hello Jarvis open YouTube")
                        dispatchRecognizedUtterance(afterWake);
                    } else {
                        // Two-step: user only said "Hello Jarvis" -> acknowledge and immediately listen for command
                        transitionState(VoicePipelineState.TEXT_TO_SPEECH);
                        ttsRegistry.speakStreamingSentences("Ya?", () -> broadcastAudioLevel(0.35));
                        lastTtsCompletedAtMs = System.currentTimeMillis();
                        broadcastAudioLevel(0.0);
                        TranscriptionResult cmdRes = captureAndTranscribeOnce();
                        if (!cmdRes.success() || cmdRes.text() == null || cmdRes.text().isBlank()) {
                            followUpWindowUntilMs = System.currentTimeMillis() + FOLLOW_UP_WINDOW_MS;
                        }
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

    private void triggerBargeInCancel() {
        ttsRegistry.stopAllSpeaking();
        Runnable cancel = this.bargeInCancelHandler;
        if (cancel != null) {
            try {
                cancel.run();
            } catch (Exception ignored) {
            }
        }
        broadcastAudioLevel(0.0);
    }

    private void dispatchRecognizedUtterance(String utterance) {
        if (isStopOnlyCommand(utterance)) {
            triggerBargeInCancel();
            transitionState(VoicePipelineState.IDLE);
            return;
        }
        log.info("[VOICE-INPUT-SUMMARY] state={} utterance='{}'", pipelineState, utterance);
        transitionState(VoicePipelineState.INTENT_PROCESSING);
        for (Consumer<String> l : utteranceStartedListeners) {
            try {
                l.accept(utterance);
            } catch (Exception ignored) {
            }
        }
        Consumer<String> handler = this.recognizedUtteranceHandler;
        if (handler != null) {
            handler.accept(utterance);
        }
        // Keep active conversation window open for 30s so follow-ups don't require "Halo Jarvis"
        followUpWindowUntilMs = System.currentTimeMillis() + FOLLOW_UP_WINDOW_MS;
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
        if (!singleCaptureInFlight.compareAndSet(false, true)) {
            return;
        }
        voiceExecutor.submit(() -> {
            try {
                transitionState(VoicePipelineState.WAKE_WORD_DETECTED);
                captureAndTranscribeInternal();
            } finally {
                singleCaptureInFlight.set(false);
            }
        });
    }

    public TranscriptionResult captureAndTranscribeOnce() {
        if (!singleCaptureInFlight.compareAndSet(false, true)) {
            return new TranscriptionResult(false, "", recognitionLanguage, "Capture already in progress.");
        }
        try {
            return captureAndTranscribeInternal();
        } finally {
            singleCaptureInFlight.set(false);
        }
    }

    private TranscriptionResult captureAndTranscribeInternal() {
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
            TranscriptionResult result = transcribeWithCloudFirst(capture.wavPath(), capture.peakRms(), true);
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
                    if (bargeInEnabled && !alwaysListeningEnabled && microphoneService.pollBargeInSpeechDetected(0.11)) {
                        log.info("Acoustic barge-in detected between TTS chunks — interrupting playback");
                        interruptAndListenAsync();
                    }
                });
            } finally {
                long now = System.currentTimeMillis();
                lastTtsCompletedAtMs = now;
                followUpWindowUntilMs = now + FOLLOW_UP_WINDOW_MS;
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
