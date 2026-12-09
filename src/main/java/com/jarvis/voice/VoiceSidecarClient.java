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

    public VoiceSidecarClient(Path sidecarScript) {
        this(sidecarScript, resolvePythonBinary());
    }

    public VoiceSidecarClient(Path sidecarScript, String pythonBinary) {
        this.sidecarScript = sidecarScript;
        this.pythonBinary = pythonBinary;
    }

    private static String resolvePythonBinary() {
        Path venvPy = Path.of("voice-engine", ".venv", "bin", "python3");
        if (Files.isExecutable(venvPy)) {
            return venvPy.toAbsolutePath().toString();
        }
        return "python3";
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
