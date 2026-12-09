package com.jarvis.voice;

import com.jarvis.util.OSDetector;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * macOS native TTS adapter powered by `say` supporting English (Daniel/Samantha) and Indonesian (Damayanti).
 */
public class MacOSTTSEngine implements TextToSpeechEngine {

    private volatile Process activeProcess;
    private final AtomicBoolean speaking = new AtomicBoolean(false);

    @Override
    public String engineId() {
        return "macos-say";
    }

    @Override
    public String displayName() {
        return "macOS Native Speech (say)";
    }

    @Override
    public boolean isAvailable() {
        return OSDetector.isMac();
    }

    @Override
    public List<String> listVoices() {
        return List.of("Daniel", "Samantha", "Damayanti");
    }

    @Override
    public boolean speakChunk(String text, String voice, double speed, double volume) {
        if (!isAvailable() || text == null || text.isBlank()) {
            return false;
        }
        int rate = (int) Math.round(185 * Math.max(0.5, Math.min(2.5, speed)));
        List<String> cmd = new ArrayList<>();
        cmd.add("say");
        if (voice != null && !voice.isBlank() && !"default".equalsIgnoreCase(voice)) {
            cmd.add("-v");
            cmd.add(voice);
        }
        cmd.add("-r");
        cmd.add(String.valueOf(rate));
        cmd.add(text);

        speaking.set(true);
        try {
            Process p = new ProcessBuilder(cmd).start();
            this.activeProcess = p;
            boolean done = p.waitFor(30, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        } finally {
            speaking.set(false);
            activeProcess = null;
        }
    }

    @Override
    public void stopSpeaking() {
        speaking.set(false);
        Process p = activeProcess;
        if (p != null && p.isAlive()) {
            p.destroyForcibly();
        }
    }

    @Override
    public boolean isSpeaking() {
        return speaking.get();
    }
}
