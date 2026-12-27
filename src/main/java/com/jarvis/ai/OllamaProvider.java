package com.jarvis.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.core.TaskCancellation;
import com.jarvis.util.JsonUtil;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Real Ollama REST API adapter (/api/chat, /api/tags, /api/embeddings) supporting NDJSON streaming and vision.
 */
public class OllamaProvider implements LLMProvider {

    private static final int MAX_VISION_WIDTH = 1280;

    private final HttpClient httpClient;
    private volatile String baseUrl;
    private volatile String currentModel;
    private volatile String visionModel;
    private volatile String embeddingModel;
    private final int timeoutSeconds;

    public OllamaProvider(String baseUrl, String currentModel, String visionModel, String embeddingModel, int timeoutSeconds) {
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.currentModel = currentModel;
        this.visionModel = visionModel == null || visionModel.isBlank() ? "qwen2.5vl:7b" : visionModel;
        this.embeddingModel = embeddingModel == null || embeddingModel.isBlank() ? "nomic-embed-text" : embeddingModel;
        this.timeoutSeconds = Math.max(5, timeoutSeconds);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(4))
                .build();
    }

    @Override
    public String providerId() {
        return "ollama-local";
    }

    @Override
    public String displayName() {
        return "Ollama (Local)";
    }

    @Override
    public String currentModel() {
        return currentModel;
    }

    @Override
    public void setCurrentModel(String model) {
        if (model != null && !model.isBlank()) {
            this.currentModel = model.trim();
        }
    }

    @Override
    public String baseUrl() {
        return baseUrl;
    }

    @Override
    public void setBaseUrl(String baseUrl) {
        if (baseUrl != null && !baseUrl.isBlank()) {
            this.baseUrl = normalizeBaseUrl(baseUrl);
        }
    }

    public void setVisionModel(String visionModel) {
        if (visionModel != null && !visionModel.isBlank()) {
            this.visionModel = visionModel.trim();
        }
    }

    public void setEmbeddingModel(String embeddingModel) {
        if (embeddingModel != null && !embeddingModel.isBlank()) {
            this.embeddingModel = embeddingModel.trim();
        }
    }

    @Override
    public boolean isLocal() {
        return true;
    }

    @Override
    public ProviderHealth checkHealth() {
        try {
            List<String> models = listModels();
            if (!models.isEmpty() && !models.contains(currentModel)) {
                // Keep configured model name visible, or auto-adopt first installed if default wasn't pulled
                String msg = "Ollama online (" + models.size() + " local models installed)";
                return new ProviderHealth(true, providerId(), displayName(), currentModel, msg, models);
            }
            return new ProviderHealth(
                    true,
                    providerId(),
                    displayName(),
                    currentModel,
                    models.isEmpty()
                            ? "Ollama daemon online at " + baseUrl + " (no models pulled yet; run `ollama pull " + currentModel + "`)"
                            : "Ollama online with model " + currentModel,
                    models
            );
        } catch (IOException e) {
            return new ProviderHealth(
                    false,
                    providerId(),
                    displayName(),
                    currentModel,
                    "Local Ollama inference unavailable at " + baseUrl + " (" + e.getMessage() + ")",
                    List.of()
            );
        }
    }

    @Override
    public List<String> listModels() throws IOException {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/tags"))
                .timeout(Duration.ofSeconds(4))
                .GET()
                .build();
        try {
            TaskCancellation.check();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (resp.statusCode() >= 400) {
                throw new IOException("HTTP " + resp.statusCode() + " from Ollama /api/tags");
            }
            JsonNode root = JsonUtil.readTree(resp.body());
            List<String> models = new ArrayList<>();
            JsonNode arr = root.path("models");
            if (arr.isArray()) {
                for (JsonNode item : arr) {
                    String name = item.path("name").asText("");
                    if (!name.isBlank()) {
                        models.add(name);
                    }
                }
            }
            return models;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted querying Ollama models", e);
        } catch (java.util.concurrent.CancellationException e) {
            throw e;
        } catch (Exception e) {
            TaskCancellation.check();
            throw new IOException("Ollama unreachable at " + baseUrl + ": " + e.getMessage(), e);
        }
    }

    @Override
    public LLMResponse generate(List<ChatTurn> messages, double temperature) throws IOException {
        long start = System.currentTimeMillis();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", currentModel);
        payload.put("stream", false);
        payload.put("messages", toOllamaMessages(messages));
        payload.put("options", Map.of("temperature", temperature));

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/chat"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.toJson(payload), StandardCharsets.UTF_8))
                .build();
        try {
            TaskCancellation.check();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (resp.statusCode() >= 400) {
                throw new IOException("Ollama error HTTP " + resp.statusCode() + ": " + resp.body());
            }
            JsonNode node = JsonUtil.readTree(resp.body());
            String content = node.path("message").path("content").asText("");
            return new LLMResponse(content, displayName(), currentModel, System.currentTimeMillis() - start, true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted waiting for Ollama completion", e);
        }
    }

    @Override
    public LLMResponse streamGenerate(List<ChatTurn> messages, double temperature, Consumer<String> tokenCallback) throws IOException {
        long start = System.currentTimeMillis();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", currentModel);
        payload.put("stream", true);
        payload.put("messages", toOllamaMessages(messages));
        payload.put("options", Map.of("temperature", temperature));

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/chat"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.toJson(payload), StandardCharsets.UTF_8))
                .build();

        StringBuilder fullText = new StringBuilder();
        try {
            TaskCancellation.check();
            HttpResponse<InputStream> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = resp.body();
                 TaskCancellation.Registration registration = TaskCancellation.onCancel(() -> {
                     try { body.close(); } catch (IOException ignored) { }
                 });
                 BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
                TaskCancellation.check();
                if (resp.statusCode() >= 400) {
                    String errBody = new String(body.readAllBytes(), StandardCharsets.UTF_8);
                    throw new IOException("Ollama streaming HTTP " + resp.statusCode() + ": " + errBody);
                }
                String line;
                while ((line = reader.readLine()) != null) {
                    TaskCancellation.check();
                    if (line.isBlank()) {
                        continue;
                    }
                    JsonNode chunk = JsonUtil.readTree(line);
                    String token = chunk.path("message").path("content").asText("");
                    if (!token.isEmpty()) {
                        fullText.append(token);
                        if (tokenCallback != null) {
                            TaskCancellation.check();
                            tokenCallback.accept(token);
                        }
                    }
                    if (chunk.path("done").asBoolean(false)) {
                        break;
                    }
                }
            }
            TaskCancellation.check();
            return new LLMResponse(fullText.toString(), displayName(), currentModel, System.currentTimeMillis() - start, true);
        } catch (IOException e) {
            TaskCancellation.check();
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted streaming from Ollama", e);
        }
    }

    @Override
    public LLMResponse analyzeImage(String prompt, String base64Png) throws IOException {
        long start = System.currentTimeMillis();
        Map<String, Object> userMsg = new LinkedHashMap<>();
        userMsg.put("role", "user");
        userMsg.put("content", prompt);
        userMsg.put("images", List.of(downscale(base64Png)));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", visionModel);
        payload.put("stream", false);
        payload.put("messages", List.of(userMsg));

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/chat"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.toJson(payload), StandardCharsets.UTF_8))
                .build();
        try {
            TaskCancellation.check();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (resp.statusCode() >= 400) {
                throw new IOException("Ollama vision HTTP " + resp.statusCode() + ": " + resp.body());
            }
            JsonNode root = JsonUtil.readTree(resp.body());
            String content = root.path("message").path("content").asText("");
            return new LLMResponse(content, displayName(), visionModel, System.currentTimeMillis() - start, true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted during Ollama visual analysis", e);
        }
    }

    /**
     * llava resizes anything large to 336px anyway, but stops reading fine text (and starts inventing
     * apps) when handed a 2560px capture. Downscale to 1280px first so OCR-ish reads stay grounded.
     */
    static String downscale(String base64Png) {
        if (base64Png == null || base64Png.isEmpty()) {
            return base64Png;
        }
        try {
            byte[] raw = Base64.getDecoder().decode(base64Png);
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(raw));
            if (src == null || src.getWidth() <= MAX_VISION_WIDTH) {
                return base64Png;
            }
            double ratio = (double) MAX_VISION_WIDTH / src.getWidth();
            BufferedImage scaled = new BufferedImage(MAX_VISION_WIDTH,
                    Math.max(1, (int) Math.round(src.getHeight() * ratio)), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = scaled.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(src, 0, 0, scaled.getWidth(), scaled.getHeight(), null);
            } finally {
                g.dispose();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(scaled, "png", out);
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (IOException | IllegalArgumentException e) {
            return base64Png;
        }
    }

    @Override
    public float[] embed(String text) throws IOException {
        Map<String, Object> payload = Map.of(
                "model", embeddingModel,
                "prompt", text
        );
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/embeddings"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.toJson(payload), StandardCharsets.UTF_8))
                .build();
        try {
            TaskCancellation.check();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (resp.statusCode() >= 400) {
                throw new IOException("Ollama embedding HTTP " + resp.statusCode());
            }
            JsonNode arr = JsonUtil.readTree(resp.body()).path("embedding");
            if (!arr.isArray() || arr.isEmpty()) {
                throw new IOException("Empty embedding vector from Ollama");
            }
            float[] vec = new float[arr.size()];
            for (int i = 0; i < arr.size(); i++) {
                vec[i] = (float) arr.get(i).asDouble();
            }
            return vec;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted requesting Ollama embeddings", e);
        }
    }

    private List<Map<String, String>> toOllamaMessages(List<ChatTurn> turns) {
        List<Map<String, String>> list = new ArrayList<>(turns.size());
        for (ChatTurn turn : turns) {
            String role = switch (turn.role().toUpperCase()) {
                case "SYSTEM" -> "system";
                case "ASSISTANT" -> "assistant";
                default -> "user";
            };
            list.add(Map.of("role", role, "content", turn.content()));
        }
        return list;
    }

    private String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return "http://127.0.0.1:11434";
        }
        String trimmed = raw.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }
}
