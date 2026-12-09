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

            ByteArrayOutputStream pcmOut = new ByteArrayOutputStream();
            byte[] buffer = new byte[3200]; // 100ms chunks at 16kHz 16-bit mono
            long deadline = System.currentTimeMillis() + (Math.max(2, maxDurationSeconds) * 1000L);
            double peakRms = 0.0;
            int trailingSilentChunks = 0;
            boolean speechDetected = false;

            while (System.currentTimeMillis() < deadline && !stopCaptureSignal.get() && !muted.get() && !paused.get()) {
                int read = line.read(buffer, 0, buffer.length);
                if (read <= 0) {
                    continue;
                }
                pcmOut.write(buffer, 0, read);
                double rms = computePcm16Rms(buffer, read);
                currentRmsLevel.set(rms);
                peakRms = Math.max(peakRms, rms);
                if (liveRmsListener != null) {
                    liveRmsListener.accept(rms);
                }

                if (rms >= 0.018) {
                    speechDetected = true;
                    trailingSilentChunks = 0;
                } else if (speechDetected) {
                    trailingSilentChunks++;
                    if (trailingSilentChunks >= 13) {
                        break;
                    }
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

            java.util.ArrayDeque<byte[]> preRoll = new java.util.ArrayDeque<>(4);
            ByteArrayOutputStream pcmOut = new ByteArrayOutputStream();
            byte[] buffer = new byte[3200]; // 100ms chunks at 16kHz 16-bit mono
            double threshold = Math.max(0.012, speechRmsThreshold);
            double peakRms = 0.0;
            boolean speechDetected = false;
            long speechDeadline = Long.MAX_VALUE;
            int trailingSilentChunks = 0;

            while (keepRunning.getAsBoolean() && !stopCaptureSignal.get() && !muted.get() && !paused.get()) {
                int read = line.read(buffer, 0, buffer.length);
                if (read <= 0) {
                    continue;
                }
                double rms = computePcm16Rms(buffer, read);
                currentRmsLevel.set(rms);

                if (!speechDetected) {
                    byte[] copy = new byte[read];
                    System.arraycopy(buffer, 0, copy, 0, read);
                    if (preRoll.size() >= 4) {
                        preRoll.removeFirst();
                    }
                    preRoll.addLast(copy);

                    if (rms >= threshold) {
                        speechDetected = true;
                        activelyCapturing.set(true);
                        speechDeadline = System.currentTimeMillis() + (Math.max(3, maxUtteranceSeconds) * 1000L);
                        for (byte[] chunk : preRoll) {
                            pcmOut.write(chunk, 0, chunk.length);
                        }
                        preRoll.clear();
                        peakRms = rms;
                        if (liveRmsListener != null) {
                            liveRmsListener.accept(rms);
                        }
                    }
                } else {
                    pcmOut.write(buffer, 0, read);
                    peakRms = Math.max(peakRms, rms);
                    if (liveRmsListener != null) {
                        liveRmsListener.accept(rms);
                    }
                    if (rms >= threshold * 0.75) {
                        trailingSilentChunks = 0;
                    } else {
                        trailingSilentChunks++;
                        if (trailingSilentChunks >= 11) {
                            break;
                        }
                    }
                    if (System.currentTimeMillis() >= speechDeadline) {
                        break;
                    }
                }
            }

            if (!speechDetected || pcmOut.size() < 6400) {
                return new CaptureSessionResult(false, null, peakRms, "No speech detected.");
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
        if (muted.get() || paused.get() || activelyCapturing.get() || !isHardwareMicrophoneAvailable()) {
            return false;
        }
        TargetDataLine line = null;
        try {
            line = openTargetLine();
            line.open(PCM_16KHZ_MONO);
            line.start();
            byte[] buf = new byte[1600]; // 50ms sample
            int read = line.read(buf, 0, buf.length);
            if (read > 0) {
                double rms = computePcm16Rms(buf, read);
                return rms >= Math.max(0.03, rmsThreshold);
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
