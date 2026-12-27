package com.jarvis.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.core.TaskCancellation;
import com.jarvis.security.SecretManager;
import com.jarvis.util.JsonUtil;

import java.io.BufferedReader;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * OpenAI-compatible Cloud AI provider adapter (/v1/chat/completions, /v1/models, /v1/embeddings)
 * supporting SSE streaming, multimodal vision, and secure SecretManager API key resolution.
 */
public class CloudAIProvider implements LLMProvider {

    private final HttpClient httpClient;
    private final SecretManager secretManager;
    private final String secretKeyRef;
    private volatile String displayName;
    private volatile String baseUrl;
    private volatile String currentModel;
    private volatile String embeddingModel;
    private volatile int timeoutSeconds;

    public CloudAIProvider(String displayName,
                           String baseUrl,
                           String currentModel,
                           String embeddingModel,
                           String secretKeyRef,
                           SecretManager secretManager,
                           int timeoutSeconds) {
        this.displayName = displayName == null ? "" : displayName.trim();
        this.baseUrl = baseUrl == null || baseUrl.isBlank() ? "" : normalizeBaseUrl(baseUrl);
        this.currentModel = currentModel == null ? "" : currentModel.trim();
        this.embeddingModel = embeddingModel == null ? "" : embeddingModel.trim();
        this.secretKeyRef = secretKeyRef == null || secretKeyRef.isBlank() ? "JARVIS_CLOUD_API_KEY" : secretKeyRef;
        this.secretManager = secretManager;
        this.timeoutSeconds = Math.max(5, Math.min(600, timeoutSeconds));
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(6))
                .build();
    }

    public int timeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = Math.max(5, Math.min(600, timeoutSeconds));
    }

    @Override
    public String providerId() {
        return "cloud-openai";
    }

    @Override
    public String displayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName == null ? "" : displayName.trim();
    }

    @Override
    public String currentModel() {
        return currentModel;
    }

    @Override
    public void setCurrentModel(String model) {
        this.currentModel = model == null ? "" : model.trim();
    }

    @Override
    public String baseUrl() {
        return baseUrl;
    }

    @Override
    public void setBaseUrl(String baseUrl) {
        this.baseUrl = normalizeBaseUrl(baseUrl);
    }

    @Override
    public boolean isLocal() {
        return false;
    }

    public boolean isApiKeyConfigured() {
        return secretManager.hasSecret(secretKeyRef);
    }

    public String secretKeyRef() {
        return secretKeyRef;
    }

    @Override
    public ProviderHealth checkHealth() {
        Optional<String> apiKey = secretManager.resolveSecret(secretKeyRef);
        if (apiKey.isEmpty()) {
            return new ProviderHealth(
                    false,
                    providerId(),
                    displayName,
                    currentModel,
                    "Cloud API key not configured (set via AI Configuration or env " + secretKeyRef + ")",
                    List.of(currentModel)
            );
        }
        try {
            List<String> models = listModels();
            return new ProviderHealth(
                    true,
                    providerId(),
                    displayName,
                    currentModel,
                    "Cloud endpoint online at " + baseUrl + " (" + models.size() + " models available)",
                    models.isEmpty() ? List.of(currentModel) : models
            );
        } catch (IOException e) {
            return new ProviderHealth(
                    false,
                    providerId(),
                    displayName,
                    currentModel,
                    "Cloud endpoint unreachable or rejected credentials: " + secretManager.redact(e.getMessage()),
                    List.of(currentModel)
            );
        }
    }

    @Override
    public List<String> listModels() throws IOException {
        String apiKey = requireApiKey();
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/models"))
                .timeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + apiKey)
                .GET()
                .build();
        try {
            TaskCancellation.check();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (resp.statusCode() >= 400) {
                throw new IOException("HTTP " + resp.statusCode() + " from " + baseUrl + "/models");
            }
            JsonNode data = JsonUtil.readTree(resp.body()).path("data");
            List<String> list = new ArrayList<>();
            if (data.isArray()) {
                for (JsonNode item : data) {
                    String id = item.path("id").asText("");
                    if (!id.isBlank()) {
                        list.add(id);
                    }
                }
            }
            return list;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted listing cloud models", e);
        }
    }

    @Override
    public LLMResponse generate(List<ChatTurn> messages, double temperature) throws IOException {
        long start = System.currentTimeMillis();
        String apiKey = requireApiKey();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", currentModel);
        payload.put("messages", toOpenAiMessages(messages));
        payload.put("temperature", temperature);
        payload.put("stream", false);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.toJson(payload), StandardCharsets.UTF_8))
                .build();
        try {
            TaskCancellation.check();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (resp.statusCode() >= 400) {
                throw new IOException("Cloud AI HTTP " + resp.statusCode() + ": " + secretManager.redact(resp.body()));
            }
            JsonNode root = JsonUtil.readTree(resp.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            return new LLMResponse(content, displayName, currentModel, System.currentTimeMillis() - start, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted waiting for Cloud AI response", e);
        }
    }

    @Override
    public LLMResponse streamGenerate(List<ChatTurn> messages, double temperature, Consumer<String> tokenCallback) throws IOException {
        long start = System.currentTimeMillis();
        String apiKey = requireApiKey();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", currentModel);
        payload.put("messages", toOpenAiMessages(messages));
        payload.put("temperature", temperature);
        payload.put("stream", true);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.toJson(payload), StandardCharsets.UTF_8))
                .build();

        StringBuilder fullText = new StringBuilder();
        StringBuilder reasoningFallback = new StringBuilder();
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
                    String err = new String(body.readAllBytes(), StandardCharsets.UTF_8);
                    throw new IOException("Cloud AI streaming HTTP " + resp.statusCode() + ": " + secretManager.redact(err));
                }
                String line;
                while ((line = reader.readLine()) != null) {
                    TaskCancellation.check();
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith(":")) {
                        continue;
                    }
                    String data = trimmed.startsWith("data:") ? trimmed.substring(5).trim() : trimmed;
                    if ("[DONE]".equals(data)) {
                        break;
                    }
                    JsonNode chunk;
                    try {
                        chunk = JsonUtil.readTree(data);
                    } catch (IOException ignored) {
                        continue;
                    }
                    if (chunk.has("error")) {
                        String errMsg = chunk.path("error").path("message").asText(chunk.path("error").toString());
                        throw new IOException("Cloud AI error (" + currentModel + "): " + secretManager.redact(errMsg));
                    }
                    JsonNode choice0 = chunk.path("choices").path(0);
                    String delta = choice0.path("delta").path("content").asText("");
                    if (delta.isEmpty()) {
                        delta = choice0.path("message").path("content").asText("");
                    }
                    if (!delta.isEmpty()) {
                        fullText.append(delta);
                        if (tokenCallback != null) {
                            TaskCancellation.check();
                            tokenCallback.accept(delta);
                        }
                    } else {
                        String reasoning = choice0.path("delta").path("reasoning_content").asText("");
                        if (!reasoning.isEmpty()) {
                            reasoningFallback.append(reasoning);
                        }
                    }
                }
            }
            TaskCancellation.check();
            if (fullText.isEmpty() && !reasoningFallback.isEmpty()) {
                fullText.append(reasoningFallback);
                if (tokenCallback != null) {
                    TaskCancellation.check();
                    tokenCallback.accept(fullText.toString());
                }
            }
            if (fullText.isEmpty()) {
                throw new IOException("Cloud AI returned empty response for model '" + currentModel + "'.");
            }
            TaskCancellation.check();
            return new LLMResponse(fullText.toString(), displayName, currentModel, System.currentTimeMillis() - start, false);
        } catch (IOException e) {
            TaskCancellation.check();
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted streaming from Cloud AI", e);
        }
    }

    @Override
    public LLMResponse analyzeImage(String prompt, String base64Png) throws IOException {
        long start = System.currentTimeMillis();
        String apiKey = requireApiKey();
        List<Map<String, Object>> contentParts = List.of(
                Map.of("type", "text", "text", prompt),
                Map.of("type", "image_url", "image_url", Map.of("url", "data:image/png;base64," + base64Png))
        );
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", currentModel);
        payload.put("messages", List.of(Map.of("role", "user", "content", contentParts)));
        payload.put("max_tokens", 800);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.toJson(payload), StandardCharsets.UTF_8))
                .build();
        try {
            TaskCancellation.check();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (resp.statusCode() >= 400) {
                throw new IOException("Cloud vision HTTP " + resp.statusCode() + ": " + secretManager.redact(resp.body()));
            }
            JsonNode root = JsonUtil.readTree(resp.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            return new LLMResponse(content, displayName, currentModel, System.currentTimeMillis() - start, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted during Cloud visual analysis", e);
        }
    }

    @Override
    public float[] embed(String text) throws IOException {
        String apiKey = requireApiKey();
        Map<String, Object> payload = Map.of(
                "model", embeddingModel,
                "input", text
        );
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/embeddings"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.toJson(payload), StandardCharsets.UTF_8))
                .build();
        try {
            TaskCancellation.check();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (resp.statusCode() >= 400) {
                throw new IOException("Cloud embedding HTTP " + resp.statusCode());
            }
            JsonNode arr = JsonUtil.readTree(resp.body()).path("data").path(0).path("embedding");
            if (!arr.isArray() || arr.isEmpty()) {
                throw new IOException("Empty embedding vector from Cloud AI");
            }
            float[] vec = new float[arr.size()];
            for (int i = 0; i < arr.size(); i++) {
                vec[i] = (float) arr.get(i).asDouble();
            }
            return vec;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted requesting Cloud embeddings", e);
        }
    }

    private String requireApiKey() throws IOException {
        return secretManager.resolveSecret(secretKeyRef)
                .orElseThrow(() -> new IOException("Cloud AI API key is not configured under " + secretKeyRef));
    }

    private List<Map<String, String>> toOpenAiMessages(List<ChatTurn> turns) {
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
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }
}
