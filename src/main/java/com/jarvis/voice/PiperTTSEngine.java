package com.jarvis.voice;

import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.FloatControl;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Neural Piper TTS adapter synthesizing WAV files locally and playing via Java Sound Clip with instant interruption.
 */
public class PiperTTSEngine implements TextToSpeechEngine {

    private final String piperBinary;
    private volatile Path modelPath;
    private volatile Process activeSynthProcess;
    private volatile Clip activeClip;
    private final AtomicBoolean speaking = new AtomicBoolean(false);

    public PiperTTSEngine(String piperBinary, Path modelPath) {
        this.piperBinary = (piperBinary == null || piperBinary.isBlank()) ? "piper" : piperBinary;
        this.modelPath = modelPath;
    }

    @Override
    public String engineId() {
        return "piper";
    }

    @Override
    public String displayName() {
        return "Piper Neural TTS";
    }

    @Override
    public boolean isAvailable() {
        if (modelPath == null || !Files.exists(modelPath)) {
            return false;
        }
        try {
            Process p = new ProcessBuilder(piperBinary, "--help").start();
            return p.waitFor(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public List<String> listVoices() {
        return modelPath != null && Files.exists(modelPath)
                ? List.of(modelPath.getFileName().toString())
                : List.of("en_US-lessac-medium.onnx");
    }

    @Override
    public boolean speakChunk(String text, String voice, double speed, double volume) {
        if (!isAvailable() || text == null || text.isBlank()) {
            return false;
        }
        speaking.set(true);
        Path wavOut = null;
        try {
            wavOut = Files.createTempFile("jarvis_piper_", ".wav");
            double lengthScale = 1.0 / Math.max(0.5, Math.min(2.5, speed));
            ProcessBuilder pb = new ProcessBuilder(
                    piperBinary,
                    "--model", modelPath.toAbsolutePath().toString(),
                    "--output_file", wavOut.toAbsolutePath().toString(),
                    "--length_scale", String.format("%.2f", lengthScale)
            );
            activeSynthProcess = pb.start();
            try (OutputStream stdin = activeSynthProcess.getOutputStream()) {
                stdin.write(text.getBytes(StandardCharsets.UTF_8));
            }
            if (!activeSynthProcess.waitFor(20, TimeUnit.SECONDS) || activeSynthProcess.exitValue() != 0) {
                return false;
            }
            if (!speaking.get()) {
                return false;
            }

            try (AudioInputStream ais = AudioSystem.getAudioInputStream(wavOut.toFile())) {
                Clip clip = AudioSystem.getClip();
                this.activeClip = clip;
                clip.open(ais);
                if (clip.isControlSupported(FloatControl.Type.MASTER_GAIN)) {
                    FloatControl gain = (FloatControl) clip.getControl(FloatControl.Type.MASTER_GAIN);
                    float dB = (float) (Math.log10(Math.max(0.01, Math.min(1.0, volume))) * 20.0);
                    gain.setValue(Math.max(gain.getMinimum(), Math.min(gain.getMaximum(), dB)));
                }
                clip.start();
                while (speaking.get() && clip.isRunning()) {
                    Thread.sleep(40);
                }
                clip.close();
            }
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            speaking.set(false);
            activeClip = null;
            activeSynthProcess = null;
            if (wavOut != null) {
                try {
                    Files.deleteIfExists(wavOut);
                } catch (Exception ignored) {
                }
            }
        }
    }

    @Override
    public void stopSpeaking() {
        speaking.set(false);
        Process p = activeSynthProcess;
        if (p != null && p.isAlive()) {
            p.destroyForcibly();
        }
        Clip c = activeClip;
        if (c != null) {
            try {
                c.stop();
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public boolean isSpeaking() {
        return speaking.get();
    }
}
