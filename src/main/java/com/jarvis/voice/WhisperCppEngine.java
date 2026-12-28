package com.jarvis.voice;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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

    private static final Logger log = LoggerFactory.getLogger(WhisperCppEngine.class);

    private static final String VOCAB_GLOSSARY =
            "Jarvis, HTML, CSS, JavaScript, TypeScript, API, REST API, SQL, MySQL, PostgreSQL, HTTP, HTTPS, JSON, Docker, Laravel, Git, GitHub, Python, Java, WhatsApp, Google Chrome, Spotify, Safari, VS Code, Terminal";
    private static final java.util.regex.Pattern BRACKET_NOISE_TAGS =
            java.util.regex.Pattern.compile("\\[[^\\]]*\\]|\\([^)]*\\)");
    private static final java.util.regex.Pattern REPEATED_GLOSSARY_HALLUCINATION =
            java.util.regex.Pattern.compile("(?i)^(?:[A-Za-z0-9.+\\s]+,\\s*)*([A-Za-z0-9.+\\s]{3,}),\\s*\\1(?:,\\s*[A-Za-z0-9.+\\s]+)*\\.?$");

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
                        "-sns",
                        "--prompt", VOCAB_GLOSSARY,
                        "-nt", "-np"
                );
                Process proc = pb.start();
                boolean done = proc.waitFor(45, TimeUnit.SECONDS);
                if (!done) {
                    proc.destroyForcibly();
                    return new TranscriptionResult(false, "", lang, "whisper.cpp transcription timed out.");
                }
                String rawOut = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                String out = cleanTranscript(rawOut);
                String err = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                if (proc.exitValue() == 0) {
                    log.info("[STT-DIAG] lang={} raw='{}' -> normalized='{}'", lang, rawOut, out);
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
                    String rawOut = res.path("text").asText("");
                    String out = cleanTranscript(rawOut);
                    log.info("[STT-DIAG] sidecar lang={} raw='{}' -> normalized='{}'", lang, rawOut, out);
                    return new TranscriptionResult(true, out, lang, res.path("note").asText("Transcribed via sidecar"));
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

    public static String cleanTranscript(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String stripped = BRACKET_NOISE_TAGS.matcher(raw).replaceAll(" ")
                .replaceAll("\\s+", " ")
                .trim();
        if (stripped.isEmpty()) {
            return "";
        }
        String noDot = stripped.replaceAll("[.!?]+$", "").trim();
        if (noDot.equalsIgnoreCase(VOCAB_GLOSSARY)
                || VOCAB_GLOSSARY.toLowerCase(java.util.Locale.ROOT).contains(noDot.toLowerCase(java.util.Locale.ROOT))
                && noDot.contains(",")
                || REPEATED_GLOSSARY_HALLUCINATION.matcher(noDot).matches()) {
            return "";
        }
        return normalizeTechnicalAcronyms(stripped);
    }

    /**
     * Repairs deterministic Indonesian phonetic collisions produced by small Whisper models on spelled-out
     * technical acronyms (e.g. "Ha-Te-Em-El" -> "hati ML" -> "HTML", "Es-Ka-El" -> "SKL" -> "SQL").
     */
    public static String normalizeTechnicalAcronyms(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String out = text;
        out = out.replaceAll("(?i)\\b(?:hati|hate|ha[\\s\\-]*te)[\\s\\-]*m[\\s\\-]*l\\b", "HTML");
        out = out.replaceAll("(?i)\\b(?:ce|se|si)[\\s\\-]*es[\\s\\-]*es\\b", "CSS");
        out = out.replaceAll("(?i)\\b(?:s[\\s\\-]*k[\\s\\-]*l|es[\\s\\-]*k[ai][\\s\\-]*el|es[\\s\\-]*kyu[\\s\\-]*el)\\b", "SQL");
        out = out.replaceAll("(?i)\\bha[\\s\\-]*te[\\s\\-]*te[\\s\\-]*pe[\\s\\-]*es\\b", "HTTPS");
        out = out.replaceAll("(?i)\\bha[\\s\\-]*te[\\s\\-]*te[\\s\\-]*pe\\b", "HTTP");
        out = out.replaceAll("(?i)\\b(?:e[\\s\\-]*p[\\s\\-]*i|ey[\\s\\-]*pi[\\s\\-]*ay|a[\\s\\-]*pe[\\s\\-]*i)\\b", "API");
        out = out.replaceAll("(?i)\\b((?:apa\\s+itu|jelaskan|tentang|buat|panggil|endpoint|rest|fetch|integrasi|pakai|belajar)\\s+)api\\b", "$1API");
        out = out.replaceAll("(?i)\\bje[\\s\\-]*son\\b", "JSON");
        out = out.replaceAll("(?i)(?:(?<=\\s)|^)\\.ger\\b|\\b(?:doker|dokker)\\b", "Docker");
        out = out.replaceAll("(?i)\\blarafel\\b", "Laravel");
        out = out.replaceAll("(?i)\\bgit[\\s\\-]*hab\\b", "GitHub");
        out = out.replaceAll("(?i)\\bpos[\\s\\-]*gres(?:[\\s\\-]*k[ai]?l)?\\b", "PostgreSQL");
        return out;
    }

    public Path modelPath() {
        return modelPath;
    }
}
