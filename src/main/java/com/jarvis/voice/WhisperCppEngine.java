package com.jarvis.voice;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Speech-to-text adapter powered by local whisper.cpp supporting Indonesian ('id'), English ('en'), and 'auto'.
 */
public class WhisperCppEngine implements SpeechToTextEngine {

    private volatile String whisperBinary;
    private volatile Path modelPath;
    private final VoiceSidecarClient sidecarClient;

    public WhisperCppEngine(String whisperBinary, Path modelPath, VoiceSidecarClient sidecarClient) {
        this.whisperBinary = (whisperBinary == null || whisperBinary.isBlank()) ? "whisper-cli" : whisperBinary;
        this.modelPath = modelPath;
        this.sidecarClient = sidecarClient;
    }

    @Override
    public String engineName() {
        return "whisper.cpp";
    }

    @Override
    public boolean isReady() {
        return isBinaryInstalled() && modelPath != null && Files.exists(modelPath);
    }

    public boolean isBinaryInstalled() {
        for (String bin : List.of(whisperBinary, "whisper-cli", "whisper-cpp")) {
            try {
                Process p = new ProcessBuilder(bin, "--help").start();
                if (p.waitFor(3, TimeUnit.SECONDS)) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    @Override
    public String statusSummary() {
        boolean binOk = isBinaryInstalled();
        boolean modelOk = modelPath != null && Files.exists(modelPath);
        if (binOk && modelOk) {
            return "whisper.cpp ready (" + modelPath.getFileName() + ")";
        }
        if (!binOk) {
            return "whisper.cpp binary ('" + whisperBinary + "') not installed on PATH. Run scripts/setup/setup_voice.sh or enter text manually.";
        }
        return "whisper.cpp GGML model missing at " + modelPath + ". Download ggml-base.bin per docs/VOICE_SETUP.md.";
    }

    @Override
    public TranscriptionResult transcribe(Path wavFile, String languageCode) {
        if (wavFile == null || !Files.exists(wavFile)) {
            return new TranscriptionResult(false, "", languageCode, "Captured WAV file does not exist.");
        }
        String lang = (languageCode == null || languageCode.isBlank()) ? "auto" : languageCode.trim();

        // 1. Try direct native whisper.cpp CLI first for lowest latency
        if (isReady()) {
            try {
                ProcessBuilder pb = new ProcessBuilder(
                        whisperBinary,
                        "-m", modelPath.toAbsolutePath().toString(),
                        "-f", wavFile.toAbsolutePath().toString(),
                        "-l", lang,
                        "-nt", "-np"
                );
                Process proc = pb.start();
                boolean done = proc.waitFor(45, TimeUnit.SECONDS);
                if (!done) {
                    proc.destroyForcibly();
                    return new TranscriptionResult(false, "", lang, "whisper.cpp transcription timed out.");
                }
                String out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                String err = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                if (proc.exitValue() == 0) {
                    return new TranscriptionResult(true, out, lang, "Transcribed via whisper.cpp");
                }
                return new TranscriptionResult(false, "", lang, "whisper.cpp failed: " + err);
            } catch (Exception ignored) {
                // Fall back to Python sidecar wrapper
            }
        }

        // 2. Delegate to Python sidecar whisper_stt.py (includes RMS silence/noise gate)
        if (sidecarClient != null) {
            try {
                JsonNode res = sidecarClient.sendRequest("transcribe", Map.of(
                        "wav_path", wavFile.toAbsolutePath().toString(),
                        "whisper_binary", whisperBinary,
                        "model_path", modelPath != null ? modelPath.toAbsolutePath().toString() : "",
                        "language", lang
                ), 45);
                if (res.path("ok").asBoolean(false)) {
                    return new TranscriptionResult(true, res.path("text").asText(""), lang, res.path("note").asText("Transcribed via sidecar"));
                }
                return new TranscriptionResult(false, "", lang, res.path("error").asText(statusSummary()));
            } catch (IOException e) {
                return new TranscriptionResult(false, "", lang, statusSummary());
            }
        }

        return new TranscriptionResult(false, "", lang, statusSummary());
    }

    public void setModelPath(Path modelPath) {
        this.modelPath = modelPath;
    }

    public Path modelPath() {
        return modelPath;
    }
}
