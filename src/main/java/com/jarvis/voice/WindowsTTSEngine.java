package com.jarvis.voice;

import com.jarvis.util.OSDetector;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Windows 10/11 native SAPI TTS adapter via PowerShell System.Speech.Synthesis.SpeechSynthesizer.
 */
public class WindowsTTSEngine implements TextToSpeechEngine {

    private volatile Process activeProcess;
    private final AtomicBoolean speaking = new AtomicBoolean(false);

    @Override
    public String engineId() {
        return "windows-sapi";
    }

    @Override
    public String displayName() {
        return "Windows Native SAPI TTS";
    }

    @Override
    public boolean isAvailable() {
        return OSDetector.isWindows();
    }

    @Override
    public List<String> listVoices() {
        return List.of("Microsoft David Desktop", "Microsoft Zira Desktop", "Microsoft Andika");
    }

    @Override
    public boolean speakChunk(String text, String voice, double speed, double volume) {
        if (!isAvailable() || text == null || text.isBlank()) {
            return false;
        }
        int sapiRate = (int) Math.round((Math.max(0.5, Math.min(2.0, speed)) - 1.0) * 6);
        int sapiVol = (int) Math.round(Math.max(0.0, Math.min(1.0, volume)) * 100);
        String safeText = text.replace("'", "''");
        StringBuilder ps = new StringBuilder("Add-Type -AssemblyName System.Speech; $s = New-Object System.Speech.Synthesis.SpeechSynthesizer; ");
        if (voice != null && !voice.isBlank() && !"default".equalsIgnoreCase(voice)) {
            ps.append("try { $s.SelectVoice('").append(voice.replace("'", "''")).append("') } catch {}; ");
        }
        ps.append("$s.Rate = ").append(sapiRate).append("; $s.Volume = ").append(sapiVol).append("; ");
        ps.append("$s.Speak('").append(safeText).append("');");

        speaking.set(true);
        try {
            Process p = new ProcessBuilder("powershell.exe", "-NoProfile", "-Command", ps.toString()).start();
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
