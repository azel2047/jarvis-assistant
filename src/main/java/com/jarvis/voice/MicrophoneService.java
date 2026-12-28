package com.jarvis.voice;

import com.jarvis.util.OSDetector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;

/**
 * Manages local 16kHz mono PCM microphone capture, permission/availability diagnostics,
 * RMS audio level metering, mute/global-pause controls, automatic device disconnection recovery,
 * and zero-retention ephemeral cleanup.
 */
public class MicrophoneService implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(MicrophoneService.class);
    public static final AudioFormat PCM_16KHZ_MONO = new AudioFormat(16000.0f, 16, 1, true, false);

    public enum MicHealthState {
        AVAILABLE,
        NO_HARDWARE_DEVICE,
        PERMISSION_DENIED,
        LINE_BUSY
    }

    public record MicHealthReport(MicHealthState state, String selectedDevice, String diagnostic, String remediationHint) {
    }

    public record CaptureSessionResult(boolean success, Path wavPath, double peakRms, String statusMessage) {
    }

    private volatile String selectedDeviceName = "DEFAULT";
    private final AtomicBoolean muted = new AtomicBoolean(false);
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final AtomicBoolean activelyCapturing = new AtomicBoolean(false);
    private final AtomicBoolean stopCaptureSignal = new AtomicBoolean(false);
    private final AtomicBoolean disconnectedState = new AtomicBoolean(false);
    private final AtomicReference<Double> currentRmsLevel = new AtomicReference<>(0.0);
    private volatile double ambientNoiseRms = 0.018;
    private volatile String deviceStatusMessage = "Ready";

    private ScheduledExecutorService watchdogExecutor;

    public List<String> listAvailableMicrophones() {
        List<String> devices = new ArrayList<>();
        devices.add("DEFAULT");
        DataLine.Info targetInfo = new DataLine.Info(TargetDataLine.class, PCM_16KHZ_MONO);
        for (Mixer.Info info : AudioSystem.getMixerInfo()) {
            try {
                Mixer mixer = AudioSystem.getMixer(info);
                if (mixer.isLineSupported(targetInfo)) {
                    devices.add(info.getName());
                }
            } catch (Exception ignored) {
            }
        }
        return devices;
    }

    public boolean isHardwareMicrophoneAvailable() {
        DataLine.Info info = new DataLine.Info(TargetDataLine.class, PCM_16KHZ_MONO);
        return AudioSystem.isLineSupported(info);
    }

    public MicHealthReport checkPermissionAndHealth() {
        if (!isHardwareMicrophoneAvailable()) {
            disconnectedState.set(true);
            return new MicHealthReport(
                    MicHealthState.NO_HARDWARE_DEVICE,
                    selectedDeviceName,
                    "No 16kHz PCM audio input device detected on host.",
                    remediationForCurrentOS()
            );
        }
        if (activelyCapturing.get()) {
            return new MicHealthReport(MicHealthState.AVAILABLE, selectedDeviceName, "Actively capturing speech locally", "");
        }
        try {
            TargetDataLine probeLine = openTargetLine();
            probeLine.open(PCM_16KHZ_MONO);
            probeLine.close();
            disconnectedState.set(false);
            deviceStatusMessage = "Ready (" + selectedDeviceName + ")";
            return new MicHealthReport(MicHealthState.AVAILABLE, selectedDeviceName, "Microphone available and authorized", "");
        } catch (SecurityException se) {
            deviceStatusMessage = "Microphone permission denied by OS";
            return new MicHealthReport(MicHealthState.PERMISSION_DENIED, selectedDeviceName, se.getMessage(), remediationForCurrentOS());
        } catch (LineUnavailableException lue) {
            deviceStatusMessage = "Microphone line busy or temporarily unavailable";
            return new MicHealthReport(MicHealthState.LINE_BUSY, selectedDeviceName, lue.getMessage(), remediationForCurrentOS());
        } catch (IllegalArgumentException iae) {
            disconnectedState.set(true);
            deviceStatusMessage = "Microphone unsupported or disconnected";
            return new MicHealthReport(MicHealthState.NO_HARDWARE_DEVICE, selectedDeviceName, iae.getMessage(), remediationForCurrentOS());
        }
    }

    public synchronized void startDeviceWatchdog(Consumer<String> statusChangeListener) {
        if (watchdogExecutor != null) {
            return;
        }
        watchdogExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "jarvis-mic-watchdog");
            t.setDaemon(true);
            return t;
        });
        watchdogExecutor.scheduleAtFixedRate(() -> {
            if (activelyCapturing.get()) {
                return;
            }
            boolean availableNow = isHardwareMicrophoneAvailable();
            boolean wasDisconnected = disconnectedState.getAndSet(!availableNow);
            if (wasDisconnected && availableNow) {
                deviceStatusMessage = "Recovered microphone input (" + selectedDeviceName + ")";
                log.info(deviceStatusMessage);
                if (statusChangeListener != null) {
                    statusChangeListener.accept(deviceStatusMessage);
                }
            } else if (!wasDisconnected && !availableNow) {
                deviceStatusMessage = "Microphone disconnected — waiting for reconnection";
                log.warn(deviceStatusMessage);
                if (statusChangeListener != null) {
                    statusChangeListener.accept(deviceStatusMessage);
                }
            }
        }, 10, 10, TimeUnit.SECONDS);
    }

    public CaptureSessionResult recordUtteranceToTempWav(int maxDurationSeconds, DoubleConsumer liveRmsListener) {
        if (muted.get() || paused.get()) {
            return new CaptureSessionResult(false, null, 0.0, "Microphone is muted or listening is paused.");
        }
        stopCaptureSignal.set(false);
        TargetDataLine line = null;
        try {
            line = openTargetLine();
            line.open(PCM_16KHZ_MONO);
            line.start();
            activelyCapturing.set(true);
            disconnectedState.set(false);
            deviceStatusMessage = "Active (" + selectedDeviceName + ")";

            java.util.ArrayDeque<byte[]> preRoll = new java.util.ArrayDeque<>(10); // 500ms pre-roll so initial consonants ("H" in HTML) never clip
            ByteArrayOutputStream pcmOut = new ByteArrayOutputStream();
            byte[] buffer = new byte[1600]; // 50ms chunks at 16kHz 16-bit LE mono
            long startMs = System.currentTimeMillis();
            long deadline = startMs + (Math.max(2, maxDurationSeconds) * 1000L);
            long noSpeechTimeoutMs = Math.min(deadline, startMs + 4500L);
            double speechStartThreshold = Math.max(0.025, Math.min(0.075, ambientNoiseRms * 1.85));
            double peakRms = 0.0;
            int trailingSilentChunks = 0;
            int voicedFrames = 0;
            int clippedSamples = 0;
            boolean speechDetected = false;

            while (System.currentTimeMillis() < deadline && !stopCaptureSignal.get() && !muted.get() && !paused.get()) {
                int read = line.read(buffer, 0, buffer.length);
                if (read <= 0) {
                    continue;
                }
                double rms = computePcm16Rms(buffer, read);
                clippedSamples += countClippedPcm16Samples(buffer, read);
                currentRmsLevel.set(rms);
                peakRms = Math.max(peakRms, rms);
                if (liveRmsListener != null) {
                    liveRmsListener.accept(rms);
                }

                if (!speechDetected) {
                    byte[] copy = new byte[read];
                    System.arraycopy(buffer, 0, copy, 0, read);
                    if (preRoll.size() >= 10) {
                        preRoll.removeFirst();
                    }
                    preRoll.addLast(copy);

                    if (rms >= speechStartThreshold) {
                        speechDetected = true;
                        voicedFrames = 1;
                        pcmOut.write( new byte[3200], 0, 3200 ); // 100ms clean zero lead-in pad for Whisper decoder
                        for (byte[] chunk : preRoll) {
                            pcmOut.write(chunk, 0, chunk.length);
                        }
                        preRoll.clear();
                    } else {
                        ambientNoiseRms = Math.max(0.010, Math.min(0.055, (ambientNoiseRms * 0.94) + (rms * 0.06)));
                        speechStartThreshold = Math.max(0.025, Math.min(0.075, ambientNoiseRms * 1.85));
                        if (System.currentTimeMillis() >= noSpeechTimeoutMs) {
                            break;
                        }
                    }
                } else {
                    pcmOut.write(buffer, 0, read);
                    double silenceThreshold = Math.max(0.019, Math.min(peakRms * 0.48, speechStartThreshold * 0.85));
                    if (rms >= silenceThreshold) {
                        voicedFrames++;
                        trailingSilentChunks = 0;
                    } else {
                        trailingSilentChunks++;
                        if (trailingSilentChunks >= 16) { // 800ms tail hangover so final consonants ("L" in HTML/SQL) stay intact
                            break;
                        }
                    }
                }
            }

            long durationMs = pcmOut.size() / 32L;
            log.info("[AUDIO-DIAG] mode=utterance speech={} durationMs={} voicedFrames={} peakRms={} ambientRms={} clippedSamples={}",
                    speechDetected, durationMs, voicedFrames,
                    String.format("%.4f", peakRms), String.format("%.4f", ambientNoiseRms), clippedSamples);

            if (maxDurationSeconds > 3 && (!speechDetected || voicedFrames < 4 || pcmOut.size() < 11200)) {
                return new CaptureSessionResult(false, null, peakRms, "No sustained speech detected.");
            }
            if (pcmOut.size() == 0) {
                for (byte[] chunk : preRoll) {
                    pcmOut.write(chunk, 0, chunk.length);
                }
            }

            byte[] pcmBytes = pcmOut.toByteArray();
            if (pcmBytes.length == 0) {
                return new CaptureSessionResult(false, null, 0.0, "No audio frames captured from microphone.");
            }

            Path tempWav = Files.createTempFile("jarvis_utterance_", ".wav");
            tempWav.toFile().deleteOnExit();
            try (AudioInputStream ais = new AudioInputStream(
                    new ByteArrayInputStream(pcmBytes),
                    PCM_16KHZ_MONO,
                    pcmBytes.length / PCM_16KHZ_MONO.getFrameSize())) {
                AudioSystem.write(ais, AudioFileFormat.Type.WAVE, tempWav.toFile());
            }

            return new CaptureSessionResult(true, tempWav, peakRms,
                    String.format("Captured %.1fs audio", pcmBytes.length / 32000.0));
        } catch (SecurityException se) {
            deviceStatusMessage = "Microphone permission denied: " + remediationForCurrentOS();
            log.warn(deviceStatusMessage);
            return new CaptureSessionResult(false, null, 0.0, deviceStatusMessage);
        } catch (LineUnavailableException | IllegalArgumentException e) {
            disconnectedState.set(true);
            deviceStatusMessage = "Microphone disconnected or unavailable: " + e.getMessage();
            log.warn(deviceStatusMessage);
            return new CaptureSessionResult(false, null, 0.0, deviceStatusMessage);
        } catch (IOException e) {
            return new CaptureSessionResult(false, null, 0.0, "Audio capture I/O failure: " + e.getMessage());
        } finally {
            activelyCapturing.set(false);
            currentRmsLevel.set(0.0);
            if (liveRmsListener != null) {
                liveRmsListener.accept(0.0);
            }
            if (line != null) {
                try {
                    line.stop();
                    line.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /**
     * Local energy-gated capture for hands-free wake-word detection.
     * Stays strictly in RAM with a 400ms pre-roll while silent; only writes a short temp WAV once speech exceeds
     * speechRmsThreshold and finishes after ~1.1s of trailing silence (or maxUtteranceSeconds).
     */
    public CaptureSessionResult waitForSpeechAndCaptureToTempWav(int maxUtteranceSeconds,
                                                                 double speechRmsThreshold,
                                                                 java.util.function.BooleanSupplier keepRunning,
                                                                 DoubleConsumer liveRmsListener) {
        if (muted.get() || paused.get() || !keepRunning.getAsBoolean()) {
            return new CaptureSessionResult(false, null, 0.0, "Microphone muted or hands-free stopped.");
        }
        stopCaptureSignal.set(false);
        TargetDataLine line = null;
        try {
            line = openTargetLine();
            line.open(PCM_16KHZ_MONO);
            line.start();
            disconnectedState.set(false);
            deviceStatusMessage = "Wake-Word Guard (" + selectedDeviceName + ")";

            java.util.ArrayDeque<byte[]> preRoll = new java.util.ArrayDeque<>(10); // 500ms pre-roll at 50ms chunks
            ByteArrayOutputStream pcmOut = new ByteArrayOutputStream();
            byte[] buffer = new byte[1600]; // 50ms chunks at 16kHz 16-bit LE mono
            double threshold = Math.max(0.016, speechRmsThreshold);
            double peakRms = 0.0;
            boolean speechDetected = false;
            long speechDeadline = Long.MAX_VALUE;
            int trailingSilentChunks = 0;
            int voicedFrames = 0;
            int clippedSamples = 0;

            while (keepRunning.getAsBoolean() && !stopCaptureSignal.get() && !muted.get() && !paused.get()) {
                int read = line.read(buffer, 0, buffer.length);
                if (read <= 0) {
                    continue;
                }
                double rms = computePcm16Rms(buffer, read);
                currentRmsLevel.set(rms);

                double effectiveThreshold = Math.max(threshold, Math.min(0.080, ambientNoiseRms * 1.90));
                if (!speechDetected) {
                    byte[] copy = new byte[read];
                    System.arraycopy(buffer, 0, copy, 0, read);
                    if (preRoll.size() >= 10) {
                        preRoll.removeFirst();
                    }
                    preRoll.addLast(copy);

                    if (rms >= effectiveThreshold) {
                        speechDetected = true;
                        voicedFrames = 1;
                        clippedSamples += countClippedPcm16Samples(buffer, read);
                        activelyCapturing.set(true);
                        speechDeadline = System.currentTimeMillis() + (Math.max(3, maxUtteranceSeconds) * 1000L);
                        pcmOut.write(new byte[3200], 0, 3200); // 100ms clean lead-in silence pad
                        for (byte[] chunk : preRoll) {
                            pcmOut.write(chunk, 0, chunk.length);
                        }
                        preRoll.clear();
                        peakRms = rms;
                        if (liveRmsListener != null) {
                            liveRmsListener.accept(rms);
                        }
                    } else {
                        ambientNoiseRms = Math.max(0.010, Math.min(0.055, (ambientNoiseRms * 0.95) + (rms * 0.05)));
                    }
                } else {
                    pcmOut.write(buffer, 0, read);
                    clippedSamples += countClippedPcm16Samples(buffer, read);
                    peakRms = Math.max(peakRms, rms);
                    if (liveRmsListener != null) {
                        liveRmsListener.accept(rms);
                    }
                    double silenceThreshold = Math.max(threshold * 0.80, Math.min(peakRms * 0.48, effectiveThreshold * 0.85));
                    if (rms >= silenceThreshold) {
                        voicedFrames++;
                        trailingSilentChunks = 0;
                    } else {
                        trailingSilentChunks++;
                        if (trailingSilentChunks >= 16) { // 800ms tail hangover
                            break;
                        }
                    }
                    if (System.currentTimeMillis() >= speechDeadline) {
                        break;
                    }
                }
            }

            if (speechDetected) {
                log.info("[AUDIO-DIAG] mode=wake-guard durationMs={} voicedFrames={} peakRms={} ambientRms={} clippedSamples={}",
                        pcmOut.size() / 32L, voicedFrames,
                        String.format("%.4f", peakRms), String.format("%.4f", ambientNoiseRms), clippedSamples);
            }

            // Require >= 5 voiced 50ms frames (250ms sustained voice) so keyboard clicks/bumps never reach Whisper
            if (!speechDetected || voicedFrames < 5 || pcmOut.size() < 14400) {
                return new CaptureSessionResult(false, null, peakRms, "Transient noise rejected by VAD.");
            }

            byte[] pcmBytes = pcmOut.toByteArray();
            Path tempWav = Files.createTempFile("jarvis_wake_", ".wav");
            tempWav.toFile().deleteOnExit();
            try (AudioInputStream ais = new AudioInputStream(
                    new ByteArrayInputStream(pcmBytes),
                    PCM_16KHZ_MONO,
                    pcmBytes.length / PCM_16KHZ_MONO.getFrameSize())) {
                AudioSystem.write(ais, AudioFileFormat.Type.WAVE, tempWav.toFile());
            }
            return new CaptureSessionResult(true, tempWav, peakRms,
                    String.format("Captured %.1fs wake utterance", pcmBytes.length / 32000.0));
        } catch (SecurityException se) {
            deviceStatusMessage = "Microphone permission denied: " + remediationForCurrentOS();
            return new CaptureSessionResult(false, null, 0.0, deviceStatusMessage);
        } catch (LineUnavailableException | IllegalArgumentException e) {
            disconnectedState.set(true);
            return new CaptureSessionResult(false, null, 0.0, "Microphone unavailable: " + e.getMessage());
        } catch (IOException e) {
            return new CaptureSessionResult(false, null, 0.0, "Audio capture I/O failure: " + e.getMessage());
        } finally {
            activelyCapturing.set(false);
            currentRmsLevel.set(0.0);
            if (liveRmsListener != null) {
                liveRmsListener.accept(0.0);
            }
            if (line != null) {
                try {
                    line.stop();
                    line.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /**
     * Monitors microphone energy briefly while TTS is speaking so user speech triggers immediate barge-in interruption.
     */
    public boolean pollBargeInSpeechDetected(double rmsThreshold) {
        return pollSustainedSpeech(rmsThreshold, 1, () -> true);
    }

    /**
     * Polls up to ~250ms (5 x 50ms frames) and returns true only when sustained near-field speech exceeds
     * rmsThreshold for at least requiredFrames frames, rejecting single-frame clicks or brief speaker peaks.
     */
    public boolean pollSustainedSpeech(double rmsThreshold, int requiredFrames, java.util.function.BooleanSupplier keepPolling) {
        if (muted.get() || paused.get() || activelyCapturing.get() || !isHardwareMicrophoneAvailable()) {
            return false;
        }
        int needed = Math.max(1, Math.min(5, requiredFrames));
        double gate = Math.max(0.035, rmsThreshold);
        TargetDataLine line = null;
        try {
            line = openTargetLine();
            line.open(PCM_16KHZ_MONO);
            line.start();
            byte[] buf = new byte[1600]; // 50ms frame
            int hits = 0;
            for (int i = 0; i < 5 && keepPolling.getAsBoolean() && !muted.get() && !paused.get(); i++) {
                int read = line.read(buf, 0, buf.length);
                if (read > 0 && computePcm16Rms(buf, read) >= gate) {
                    hits++;
                    if (hits >= needed) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (line != null) {
                try {
                    line.stop();
                    line.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void cleanupEphemeralAudio(Path wavPath, boolean retainAudio) {
        if (!retainAudio && wavPath != null) {
            try {
                Files.deleteIfExists(wavPath);
            } catch (IOException ignored) {
            }
        }
    }

    public void stopCurrentCapture() {
        stopCaptureSignal.set(true);
    }

    private TargetDataLine openTargetLine() throws LineUnavailableException {
        DataLine.Info targetInfo = new DataLine.Info(TargetDataLine.class, PCM_16KHZ_MONO);
        if (!"DEFAULT".equalsIgnoreCase(selectedDeviceName)) {
            for (Mixer.Info info : AudioSystem.getMixerInfo()) {
                if (info.getName().equalsIgnoreCase(selectedDeviceName)) {
                    Mixer mixer = AudioSystem.getMixer(info);
                    if (mixer.isLineSupported(targetInfo)) {
                        return (TargetDataLine) mixer.getLine(targetInfo);
                    }
                }
            }
            log.info("Selected mic '{}' disconnected; recovering via system default input", selectedDeviceName);
        }
        return (TargetDataLine) AudioSystem.getLine(targetInfo);
    }

    private static String remediationForCurrentOS() {
        if (OSDetector.isMac()) {
            return "Grant Microphone access in macOS System Settings -> Privacy & Security -> Microphone.";
        }
        if (OSDetector.isWindows()) {
            return "Enable desktop app microphone access in Windows Settings -> Privacy & Security -> Microphone.";
        }
        return "Verify an input source is connected and unmuted in PulseAudio/PipeWire/ALSA (`pactl list sources short`).";
    }

    public static int countClippedPcm16Samples(byte[] buffer, int length) {
        int samples = length / 2;
        int clipped = 0;
        for (int i = 0; i < samples * 2; i += 2) {
            short sample = (short) ((buffer[i + 1] << 8) | (buffer[i] & 0xFF));
            if (sample >= 32700 || sample <= -32700) {
                clipped++;
            }
        }
        return clipped;
    }

    public static double computePcm16Rms(byte[] buffer, int length) {
        int samples = length / 2;
        if (samples == 0) {
            return 0.0;
        }
        double sumSq = 0.0;
        for (int i = 0; i < samples * 2; i += 2) {
            short sample = (short) ((buffer[i + 1] << 8) | (buffer[i] & 0xFF));
            double norm = sample / 32768.0;
            sumSq += norm * norm;
        }
        return Math.min(1.0, Math.sqrt(sumSq / samples));
    }

    public String selectedDeviceName() {
        return selectedDeviceName;
    }

    public void setSelectedDeviceName(String selectedDeviceName) {
        if (selectedDeviceName != null && !selectedDeviceName.isBlank()) {
            this.selectedDeviceName = selectedDeviceName;
        }
    }

    public boolean isMuted() {
        return muted.get();
    }

    public void setMuted(boolean isMuted) {
        muted.set(isMuted);
        if (isMuted) {
            stopCurrentCapture();
        }
    }

    public boolean isPaused() {
        return paused.get();
    }

    public void setPaused(boolean isPaused) {
        paused.set(isPaused);
        if (isPaused) {
            stopCurrentCapture();
        }
    }

    public boolean isActivelyCapturing() {
        return activelyCapturing.get();
    }

    public double currentRmsLevel() {
        return currentRmsLevel.get();
    }

    public String deviceStatusMessage() {
        return deviceStatusMessage;
    }

    @Override
    public synchronized void close() {
        stopCurrentCapture();
        if (watchdogExecutor != null) {
            watchdogExecutor.shutdownNow();
            watchdogExecutor = null;
        }
    }
}
