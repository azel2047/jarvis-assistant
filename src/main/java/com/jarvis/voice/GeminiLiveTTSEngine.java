package com.jarvis.voice;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.security.SecretManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Gemini Live / Native Audio TTS adapter bridged through the Python voice sidecar.
 * Supports low-latency streaming playback, instant barge-in interruption, and graceful fallback.
 */
public class GeminiLiveTTSEngine implements TextToSpeechEngine {

    private static final Logger log = LoggerFactory.getLogger(GeminiLiveTTSEngine.class);

    public static final String ENGINE_ID = "gemini-live";
    public static final String SECRET_KEY_NAME = "GEMINI_API_KEY";
    public static final String DEFAULT_MODEL = "gemini-2.5-flash-native-audio-preview-12-2025";
    public static final String DEFAULT_VOICE = "Fenrir";
    public static final String DEFAULT_SYSTEM_INSTRUCTION =
            "Kamu adalah J.A.R.V.I.S. Bacakan teks yang diberikan dalam Bahasa Indonesia "
                    + "secara natural, jelas, tegas, dan ringkas tanpa menambah informasi baru.";

    private final VoiceSidecarClient sidecarClient;
    private final SecretManager secretManager;
    private volatile String model;
    private volatile String defaultVoice;
    private volatile String systemInstruction;
    private volatile int timeoutSeconds;
    private final AtomicBoolean speaking = new AtomicBoolean(false);
    private volatile long lastHealthCheckMs = 0L;
    private volatile boolean lastSidecarReady = false;

    public GeminiLiveTTSEngine(VoiceSidecarClient sidecarClient,
                               SecretManager secretManager,
                               String model,
                               String defaultVoice,
                               String systemInstruction,
                               int timeoutSeconds) {
        this.sidecarClient = sidecarClient;
        this.secretManager = secretManager;
        this.model = (model == null || model.isBlank()) ? DEFAULT_MODEL : model.trim();
        this.defaultVoice = (defaultVoice == null || defaultVoice.isBlank()) ? DEFAULT_VOICE : defaultVoice.trim();
        this.systemInstruction = (systemInstruction == null || systemInstruction.isBlank())
                ? DEFAULT_SYSTEM_INSTRUCTION : systemInstruction.trim();
        this.timeoutSeconds = Math.max(5, timeoutSeconds);
    }

    @Override
    public String engineId() {
        return ENGINE_ID;
    }

    @Override
    public String displayName() {
        return "Gemini Live Native Audio";
    }

    @Override
    public boolean isAvailable() {
        if (sidecarClient == null || !hasApiKey()) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastHealthCheckMs < 10_000L) {
            return lastSidecarReady;
        }
        try {
            JsonNode health = sidecarClient.sendRequest("health", Map.of(), 3);
            lastSidecarReady = health != null && health.path("geminiLive").asBoolean(false);
        } catch (Exception e) {
            lastSidecarReady = false;
        } finally {
            lastHealthCheckMs = now;
        }
        return lastSidecarReady;
    }

    private boolean hasApiKey() {
        if (secretManager != null) {
            String secret = secretManager.resolveSecret(SECRET_KEY_NAME).orElse("");
            if (!secret.isBlank()) {
                return true;
            }
        }
        String env = System.getenv(SECRET_KEY_NAME);
        return env != null && !env.isBlank();
    }

    @Override
    public List<String> listVoices() {
        return List.of("Fenrir", "Puck", "Charon", "Kore", "Aoede");
    }

    @Override
    public boolean speakChunk(String text, String voice, double speed, double volume) {
        if (text == null || text.isBlank() || !isAvailable()) {
            return false;
        }
        String resolvedVoice = (voice == null || voice.isBlank() || "default".equalsIgnoreCase(voice))
                ? defaultVoice
                : voice.trim();

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("text", text);
        params.put("model", model);
        params.put("voice", resolvedVoice);
        params.put("system_instruction", systemInstruction);
        params.put("volume", Math.max(0.0, Math.min(1.0, volume)));
        params.put("timeout_seconds", timeoutSeconds);

        speaking.set(true);
        try {
            // Allow up to 180s for long spoken paragraphs; Python enforces fast 10-12s initial-audio timeout
            long rpcTimeoutSeconds = Math.max(180L, timeoutSeconds * 6L);
            JsonNode res = sidecarClient.sendRequest("gemini_tts_speak", params, rpcTimeoutSeconds);
            if (!speaking.get() || (res != null && res.path("interrupted").asBoolean(false))) {
                return true;
            }
            if (res == null) {
                sendStopQuietly();
                return false;
            }
            boolean ok = res.path("ok").asBoolean(false) && res.path("success").asBoolean(false);
            if (!ok) {
                sendStopQuietly();
                // Never fall back to macOS 'say' if Gemini Live already played partial audio (prevents double voice!)
                if (res.path("received_audio").asBoolean(false)) {
                    return true;
                }
                String err = res.path("error").asText("");
                log.warn("Gemini Live TTS failed before audio playback: {}", err.isBlank() ? res.toString() : err);
            }
            return ok;
        } catch (Exception e) {
            sendStopQuietly();
            if (!speaking.get()) {
                return true;
            }
            log.warn("Gemini Live TTS sidecar error: {}", e.getMessage());
            return false;
        } finally {
            speaking.set(false);
        }
    }

    private void sendStopQuietly() {
        if (sidecarClient == null) {
            return;
        }
        try {
            sidecarClient.sendRequest("gemini_tts_stop", Map.of(), 2);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void stopSpeaking() {
        boolean wasSpeaking = speaking.getAndSet(false);
        if (!wasSpeaking || sidecarClient == null) {
            return;
        }
        sendStopQuietly();
    }

    @Override
    public boolean isSpeaking() {
        return speaking.get();
    }

    public String model() {
        return model;
    }

    public void setModel(String model) {
        if (model != null && !model.isBlank()) {
            this.model = model.trim();
        }
    }
}
