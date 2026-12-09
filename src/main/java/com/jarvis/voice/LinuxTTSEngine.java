package com.jarvis.voice;

import com.jarvis.util.OSDetector;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Linux native TTS adapter powered by espeak-ng supporting English ('en') and Bahasa Indonesia ('id'),
 * configurable speed/volume, and immediate process termination on interruption.
 */
public class LinuxTTSEngine implements TextToSpeechEngine {

    private volatile Process activeProcess;
    private final AtomicBoolean speaking = new AtomicBoolean(false);

    @Override
    public String engineId() {
        return "linux-espeak";
    }

    @Override
    public String displayName() {
        return "Linux Native TTS (espeak-ng)";
    }

    @Override
    public boolean isAvailable() {
        if (!OSDetector.isLinux()) {
            return false;
        }
        try {
            Process p = new ProcessBuilder("espeak-ng", "--version").start();
            return p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public List<String> listVoices() {
        return List.of("en-gb", "en-us", "id");
    }

    @Override
    public boolean speakChunk(String text, String voice, double speed, double volume) {
        if (!isAvailable() || text == null || text.isBlank()) {
            return false;
        }
        String selectedVoice = resolveVoice(text, voice);
        int wpm = (int) Math.round(170 * Math.max(0.5, Math.min(2.5, speed)));
        int amp = (int) Math.round(200 * Math.max(0.0, Math.min(1.0, volume)));

        speaking.set(true);
        try {
            Process proc = new ProcessBuilder(
                    "espeak-ng",
                    "-v", selectedVoice,
                    "-s", String.valueOf(wpm),
                    "-a", String.valueOf(amp),
                    text
            ).start();
            this.activeProcess = proc;
            boolean done = proc.waitFor(30, TimeUnit.SECONDS);
            if (!done) {
                proc.destroyForcibly();
                return false;
            }
            return proc.exitValue() == 0;
        } catch (Exception e) {
            return false;
        } finally {
            speaking.set(false);
            activeProcess = null;
        }
    }

    private String resolveVoice(String text, String requestedVoice) {
        if (requestedVoice != null && !requestedVoice.isBlank() && !"default".equalsIgnoreCase(requestedVoice)) {
            return requestedVoice;
        }
        String padded = " " + text.toLowerCase(Locale.ROOT).replaceAll("[^a-z\\s]", " ") + " ";
        for (String marker : List.of(" saya ", " anda ", " tidak ", " berhasil ", " selamat ",
                " sistem ", " proyek ", " pengingat ", " cuaca ", " layar ", " silakan ", " terima kasih ")) {
            if (padded.contains(marker)) {
                return "id";
            }
        }
        return "en-gb";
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
