package com.jarvis.voice;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.security.SecretManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Cloud speech-to-text via Gemini audio understanding, bridged through the Python voice sidecar.
 * Only used for near-field speech that already passed the local VAD/RMS gate; the always-on
 * first stage stays on local whisper.cpp so ambient audio never leaves the machine.
 */
public class GeminiSttEngine implements SpeechToTextEngine {

    private static final Logger log = LoggerFactory.getLogger(GeminiSttEngine.class);

    public static final String DEFAULT_MODEL = "gemini-3.5-flash-lite";

    private final VoiceSidecarClient sidecarClient;
    private final SecretManager secretManager;
    private final boolean enabled;
    private volatile String model;
    private volatile String hintTerms = "";
    private final int timeoutSeconds;
    private volatile long cooldownUntilMs = 0L;

    public GeminiSttEngine(VoiceSidecarClient sidecarClient, SecretManager secretManager,
                           boolean enabled, String model, int timeoutSeconds) {
        this.sidecarClient = sidecarClient;
        this.secretManager = secretManager;
        this.enabled = enabled;
        this.model = (model == null || model.isBlank()) ? DEFAULT_MODEL : model.trim();
        this.timeoutSeconds = Math.max(4, timeoutSeconds);
    }

    /** Comma-separated contact names used only to bias spelling (e.g. "Aldo, Gilang"). */
    public void setHintTerms(String hintTerms) {
        this.hintTerms = hintTerms == null ? "" : hintTerms.trim();
    }

    @Override
    public String engineName() {
        return "gemini-stt";
    }

    @Override
    public boolean isReady() {
        if (!enabled || sidecarClient == null || System.currentTimeMillis() < cooldownUntilMs) {
            return false;
        }
        if (secretManager != null && secretManager.resolveSecret(GeminiLiveTTSEngine.SECRET_KEY_NAME).filter(s -> !s.isBlank()).isPresent()) {
            return true;
        }
        String env = System.getenv(GeminiLiveTTSEngine.SECRET_KEY_NAME);
        return env != null && !env.isBlank();
    }

    @Override
    public String statusSummary() {
        return enabled ? "Gemini STT (" + model + ")" + (isReady() ? " ready" : " unavailable") : "Gemini STT disabled";
    }

    @Override
    public TranscriptionResult transcribe(Path wavFile, String languageCode) {
        String lang = (languageCode == null || languageCode.isBlank() || "auto".equalsIgnoreCase(languageCode)) ? "id" : languageCode.trim();
        if (!isReady() || wavFile == null || !Files.exists(wavFile)) {
            return new TranscriptionResult(false, "", lang, "Gemini STT not available");
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("wav_path", wavFile.toAbsolutePath().toString());
        params.put("model", model);
        params.put("language", lang);
        params.put("timeout_seconds", timeoutSeconds);
        params.put("hint_terms", hintTerms);
        try {
            JsonNode res = sidecarClient.sendRequest("gemini_transcribe", params, timeoutSeconds + 4L);
            if (res != null && res.path("ok").asBoolean(false)) {
                String raw = res.path("text").asText("");
                String text = WhisperCppEngine.cleanTranscript(raw);
                log.info("[STT-DIAG] gemini raw='{}' -> normalized='{}'", raw, text);
                return new TranscriptionResult(true, text, lang, "Transcribed via Gemini");
            }
            String err = res == null ? "no response" : res.path("error").asText("unknown error");
            log.warn("Gemini STT failed, falling back to local whisper: {}", err);
            cooldownUntilMs = System.currentTimeMillis() + 20_000L;
            return new TranscriptionResult(false, "", lang, err);
        } catch (Exception e) {
            log.warn("Gemini STT sidecar error, falling back to local whisper: {}", e.getMessage());
            cooldownUntilMs = System.currentTimeMillis() + 20_000L;
            return new TranscriptionResult(false, "", lang, e.getMessage());
        }
    }
}
