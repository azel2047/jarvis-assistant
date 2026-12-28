package com.jarvis.voice;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.util.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.DoubleConsumer;

/**
 * Manages JSON-RPC stdio communication with the Python local voice sidecar (voice-engine/jarvis_voice_daemon.py).
 */
public class VoiceSidecarClient implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(VoiceSidecarClient.class);

    private final Path sidecarScript;
    private final String pythonBinary;
    private volatile Process process;
    private volatile BufferedWriter stdinWriter;
    private final AtomicLong reqSeq = new AtomicLong(1);
    private final Map<Long, CompletableFuture<JsonNode>> pendingRequests = new ConcurrentHashMap<>();
    private volatile DoubleConsumer wakeWordEventCallback;
    private volatile java.util.function.Supplier<Map<String, String>> extraEnvSupplier;

    public VoiceSidecarClient(Path sidecarScript) {
        this(com.jarvis.util.RuntimePaths.resource(sidecarScript),
                resolvePythonBinary(com.jarvis.util.RuntimePaths.resource(sidecarScript)));
    }

    public VoiceSidecarClient(Path sidecarScript, String pythonBinary) {
        this.sidecarScript = com.jarvis.util.RuntimePaths.resource(sidecarScript);
        this.pythonBinary = pythonBinary;
    }

    public String pythonBinary() {
        return pythonBinary;
    }

    static String resolvePythonBinary(Path sidecarScript) {
        String envPython = System.getenv("JARVIS_PYTHON");
        if (envPython != null && !envPython.isBlank() && Files.isExecutable(Path.of(envPython.trim()))) {
            return envPython.trim();
        }
        Path sidecarDir = (sidecarScript != null && sidecarScript.toAbsolutePath().getParent() != null)
                ? sidecarScript.toAbsolutePath().getParent()
                : com.jarvis.util.RuntimePaths.resource(Path.of("voice-engine/jarvis_voice_daemon.py")).getParent();
        for (Path candidate : java.util.List.of(
                sidecarDir.resolve(".venv").resolve("bin").resolve("python3"),
                sidecarDir.resolve(".venv").resolve("Scripts").resolve("python.exe"),
                Path.of("/opt/homebrew/bin/python3"),
                Path.of("/usr/local/bin/python3")
        )) {
            if (Files.isExecutable(candidate)) {
                return candidate.toAbsolutePath().toString();
            }
        }
        return "python3";
    }

    public void setExtraEnvironmentSupplier(java.util.function.Supplier<Map<String, String>> supplier) {
        this.extraEnvSupplier = supplier;
    }

    public synchronized boolean ensureStarted() {
        if (process != null && process.isAlive()) {
            return true;
        }
        if (!Files.exists(sidecarScript)) {
            log.debug("Voice sidecar script not found at {}", sidecarScript);
            return false;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(pythonBinary, sidecarScript.toAbsolutePath().toString());
            Map<String, String> env = pb.environment();
            // GUI-launched IDEs (e.g. IntelliJ IDEA on macOS) omit /usr/local/bin and /opt/homebrew/bin from PATH
            if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
                String currentPath = env.getOrDefault("PATH", "/usr/bin:/bin");
                String extra = "/opt/homebrew/bin:/usr/local/bin";
                if (!currentPath.contains("/usr/local/bin")) {
                    env.put("PATH", extra + ":" + currentPath);
                }
            }
            java.util.function.Supplier<Map<String, String>> supplier = this.extraEnvSupplier;
            if (supplier != null) {
                Map<String, String> extraEnv = supplier.get();
                if (extraEnv != null) {
                    extraEnv.forEach((k, v) -> {
                        if (k != null && v != null && !v.isBlank()) {
                            env.put(k, v);
                        }
                    });
                }
            }
            this.process = pb.start();
            this.stdinWriter = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            Thread readerThread = new Thread(this::readStdoutLoop, "jarvis-voice-sidecar-reader");
            readerThread.setDaemon(true);
            readerThread.start();
            return true;
        } catch (IOException e) {
            log.warn("Could not start Python voice sidecar: {}", e.getMessage());
            return false;
        }
    }

    public void setWakeWordEventCallback(DoubleConsumer callback) {
        this.wakeWordEventCallback = callback;
    }

    public JsonNode sendRequest(String action, Map<String, Object> params, long timeoutSeconds) throws IOException {
        if (!ensureStarted()) {
            throw new IOException("Python voice sidecar is not running");
        }
        long id = reqSeq.getAndIncrement();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", id);
        payload.put("action", action);
        if (params != null) {
            payload.putAll(params);
        }

        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        pendingRequests.put(id, future);
        try {
            synchronized (this) {
                stdinWriter.write(JsonUtil.toJson(payload));
                stdinWriter.newLine();
                stdinWriter.flush();
            }
            return future.get(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
        } catch (Exception e) {
            pendingRequests.remove(id);
            throw new IOException("Voice sidecar call '" + action + "' failed: " + e.getMessage(), e);
        }
    }

    private void readStdoutLoop() {
        Process p = this.process;
        if (p == null) {
            return;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    JsonNode msg = JsonUtil.readTree(line);
                    if ("WAKE_WORD_DETECTED".equals(msg.path("event").asText(""))) {
                        DoubleConsumer cb = this.wakeWordEventCallback;
                        if (cb != null) {
                            cb.accept(msg.path("score").asDouble(1.0));
                        }
                        continue;
                    }
                    if (msg.hasNonNull("id")) {
                        long id = msg.get("id").asLong();
                        CompletableFuture<JsonNode> fut = pendingRequests.remove(id);
                        if (fut != null) {
                            fut.complete(msg);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (IOException ignored) {
        } finally {
            IOException closedEx = new IOException("Python voice sidecar stdout closed");
            pendingRequests.forEach((id, fut) -> fut.completeExceptionally(closedEx));
            pendingRequests.clear();
        }
    }

    @Override
    public synchronized void close() {
        if (process != null && process.isAlive()) {
            try {
                stdinWriter.write("{\"id\":0,\"action\":\"shutdown\"}\n");
                stdinWriter.flush();
                process.waitFor(1, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }
            process.destroyForcibly();
        }
        process = null;
        pendingRequests.clear();
    }
}
