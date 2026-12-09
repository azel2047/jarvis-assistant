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
        if (preferredEngineId != null && !"auto".equalsIgnoreCase(preferredEngineId)) {
            TextToSpeechEngine explicit = engines.get(preferredEngineId);
            if (explicit != null && explicit.isAvailable()) {
                return explicit;
            }
        }
        // Prefer neural Piper if installed with ONNX model, else OS native adapter
        TextToSpeechEngine piper = engines.get("piper");
        if (piper != null && piper.isAvailable()) {
            return piper;
        }
        for (TextToSpeechEngine engine : engines.values()) {
            if (engine.isAvailable()) {
                return engine;
            }
        }
        return null;
    }

    public boolean speakStreamingSentences(String fullText, Runnable onChunkStarted) {
        if (fullText == null || fullText.isBlank()) {
            return false;
        }
        TextToSpeechEngine engine = selectActiveEngine();
        if (engine == null) {
            return false;
        }
        interrupted.set(false);
        this.currentlySpeakingEngine = engine;
        String[] sentences = fullText.split("(?<=[.!?])\\s+");
        boolean anySpoken = false;
        try {
            for (String sentence : sentences) {
                if (interrupted.get() || sentence.isBlank()) {
                    break;
                }
                if (onChunkStarted != null) {
                    onChunkStarted.run();
                }
                boolean ok = engine.speakChunk(sentence.trim(), voice, speed, volume);
                anySpoken = anySpoken || ok;
            }
            return anySpoken;
        } finally {
            this.currentlySpeakingEngine = null;
        }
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
