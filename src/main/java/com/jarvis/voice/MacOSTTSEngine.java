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
        String resolvedVoice = resolveVoice(text, voice);
        List<String> cmd = new ArrayList<>();
        cmd.add("say");
        if (resolvedVoice != null && !resolvedVoice.isBlank() && !"default".equalsIgnoreCase(resolvedVoice)) {
            cmd.add("-v");
            cmd.add(resolvedVoice);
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

    private String resolveVoice(String text, String requestedVoice) {
        if (requestedVoice != null && !requestedVoice.isBlank() && !"default".equalsIgnoreCase(requestedVoice)) {
            return requestedVoice;
        }
        String lower = " " + text.toLowerCase(java.util.Locale.ROOT) + " ";
        for (String marker : List.of(" yang ", " adalah ", " untuk ", " dengan ", " tidak ", " saya ", " anda ", " bisa ", " dalam ", " atau ", " selamat ", " terima kasih ")) {
            if (lower.contains(marker)) {
                return "Damayanti";
            }
        }
        return requestedVoice;
    }
}
