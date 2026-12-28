package com.jarvis.voice;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Registry of TTS adapters supporting sentence-chunked streaming playback and immediate interruption.
 */
public class TTSRegistry {

    private final Map<String, TextToSpeechEngine> engines = new LinkedHashMap<>();
    private volatile String preferredEngineId = "auto";
    private volatile String voice = "default";
    private volatile double speed = 1.0;
    private volatile double volume = 0.85;
    private final AtomicBoolean interrupted = new AtomicBoolean(false);
    private volatile TextToSpeechEngine currentlySpeakingEngine;

    public void register(TextToSpeechEngine engine) {
        engines.put(engine.engineId(), engine);
    }

    public TextToSpeechEngine selectActiveEngine() {
        List<TextToSpeechEngine> candidates = selectCandidateEngines();
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private List<TextToSpeechEngine> selectCandidateEngines() {
        if (preferredEngineId != null && !"auto".equalsIgnoreCase(preferredEngineId)) {
            TextToSpeechEngine explicit = engines.get(preferredEngineId);
            return (explicit != null && explicit.isAvailable()) ? List.of(explicit) : List.of();
        }
        List<TextToSpeechEngine> ordered = new ArrayList<>();
        // In "auto" mode only: prefer Gemini Live Native Audio, then local Piper, then OS native
        for (String id : List.of(GeminiLiveTTSEngine.ENGINE_ID, "piper")) {
            TextToSpeechEngine e = engines.get(id);
            if (e != null && e.isAvailable() && !ordered.contains(e)) {
                ordered.add(e);
            }
        }
        for (TextToSpeechEngine engine : engines.values()) {
            if (engine.isAvailable() && !ordered.contains(engine)) {
                ordered.add(engine);
            }
        }
        return ordered;
    }

    public boolean speakStreamingSentences(String fullText, Runnable onChunkStarted) {
        if (fullText == null || fullText.isBlank()) {
            return false;
        }
        List<TextToSpeechEngine> candidates = selectCandidateEngines();
        if (candidates.isEmpty()) {
            return false;
        }
        interrupted.set(false);
        for (TextToSpeechEngine engine : candidates) {
            if (interrupted.get()) {
                return false;
            }
            this.currentlySpeakingEngine = engine;
            try {
                boolean ok;
                if (GeminiLiveTTSEngine.ENGINE_ID.equals(engine.engineId())) {
                    if (onChunkStarted != null) {
                        onChunkStarted.run();
                    }
                    ok = engine.speakChunk(fullText.trim(), voice, speed, volume);
                } else {
                    String[] sentences = fullText.split("(?<=[.!?])\\s+");
                    boolean anySpoken = false;
                    for (String sentence : sentences) {
                        if (interrupted.get() || sentence.isBlank()) {
                            break;
                        }
                        if (onChunkStarted != null) {
                            onChunkStarted.run();
                        }
                        boolean chunkOk = engine.speakChunk(sentence.trim(), voice, speed, volume);
                        anySpoken = anySpoken || chunkOk;
                    }
                    ok = anySpoken;
                }
                if (ok || interrupted.get()) {
                    return ok;
                }
                // Ensure failed engine is completely stopped before attempting fallback engine
                engine.stopSpeaking();
            } finally {
                this.currentlySpeakingEngine = null;
            }
        }
        return false;
    }

    public void stopAllSpeaking() {
        interrupted.set(true);
        TextToSpeechEngine active = this.currentlySpeakingEngine;
        if (active != null) {
            active.stopSpeaking();
        }
        for (TextToSpeechEngine engine : engines.values()) {
            engine.stopSpeaking();
        }
    }

    public boolean isSpeaking() {
        TextToSpeechEngine active = this.currentlySpeakingEngine;
        return active != null && active.isSpeaking();
    }

    public List<TextToSpeechEngine> listEngines() {
        return new ArrayList<>(engines.values());
    }

    public String preferredEngineId() {
        return preferredEngineId;
    }

    public void setPreferredEngineId(String preferredEngineId) {
        this.preferredEngineId = preferredEngineId;
    }

    public String voice() {
        return voice;
    }

    public void setVoice(String voice) {
        this.voice = voice;
    }

    public double speed() {
        return speed;
    }

    public void setSpeed(double speed) {
        this.speed = Math.max(0.5, Math.min(2.5, speed));
    }

    public double volume() {
        return volume;
    }

    public void setVolume(double volume) {
        this.volume = Math.max(0.0, Math.min(1.0, volume));
    }
}
