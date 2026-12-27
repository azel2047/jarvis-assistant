package com.jarvis.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.core.TaskCancellation;
import com.jarvis.security.SecretManager;
import com.jarvis.util.JsonUtil;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Direct Ollama Cloud adapter targeting https://ollama.com/v1 with Bearer API key authentication,
 * OpenAI-compatible /chat/completions, SSE token streaming, model discovery (/models + /api/tags fallback),
 * connection testing, actionable HTTP status diagnostics, and configurable request timeouts.
 */
public class OllamaCloudProvider implements LLMProvider {

    public static final String DEFAULT_ENDPOINT = "https://ollama.com/v1";
    public static final String SECRET_KEY_REF = "JARVIS_OLLAMA_CLOUD_API_KEY";

    private static final List<String> KNOWN_CLOUD_MODELS = List.of(
            "gpt-oss:120b",
            "gpt-oss:20b",
            "deepseek-v3.1:671b",
            "qwen3-coder:480b",
            "llama3.3:70b"
    );

    private final HttpClient httpClient;
    private final SecretManager secretManager;
    private final String secretKeyRef;
    private volatile String baseUrl;
    private volatile String currentModel;
    private volatile String embeddingModel;
    private volatile int timeoutSeconds;

    public OllamaCloudProvider(String baseUrl,
                               String currentModel,
                               String embeddingModel,
                               String secretKeyRef,
                               SecretManager secretManager,
                               int timeoutSeconds) {
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.currentModel = (currentModel == null || currentModel.isBlank()) ? "gpt-oss:120b" : currentModel.trim();
        this.embeddingModel = (embeddingModel == null || embeddingModel.isBlank()) ? "nomic-embed-text" : embeddingModel.trim();
        this.secretKeyRef = (secretKeyRef == null || secretKeyRef.isBlank()) ? SECRET_KEY_REF : secretKeyRef.trim();
        this.secretManager = secretManager;
        this.timeoutSeconds = clampTimeout(timeoutSeconds);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public String providerId() {
        return "ollama-cloud";
    }

    @Override
    public String displayName() {
        return "Ollama Cloud (ollama.com)";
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

    public int timeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = clampTimeout(timeoutSeconds);
    }

    public boolean isApiKeyConfigured() {
        return secretManager.hasSecret(secretKeyRef);
    }

    public String secretKeyRef() {
        return secretKeyRef;
    }

    @Override
    public boolean isLocal() {
        return false;
    }

    @Override
    public ProviderHealth checkHealth() {
        Optional<String> apiKeyOpt = secretManager.resolveSecret(secretKeyRef);
        if (apiKeyOpt.isEmpty()) {
            return new ProviderHealth(
                    false,
                    providerId(),
                    displayName(),
                    currentModel,
                    "Ollama Cloud API key not configured. Enter your Bearer API key in 08 AI Configuration or set env " + secretKeyRef + " / OLLAMA_API_KEY.",
                    KNOWN_CLOUD_MODELS
            );
        }
        try {
            List<String> discovered = listModels();
            List<String> merged = discovered.isEmpty() ? KNOWN_CLOUD_MODELS : discovered;
            return new ProviderHealth(
                    true,
                    providerId(),
                    displayName(),
                    currentModel,
                    "Authenticated with Ollama Cloud at " + baseUrl + " (" + discovered.size() + " models discovered; timeout=" + timeoutSeconds + "s)",
                    merged
            );
        } catch (IOException e) {
            return new ProviderHealth(
                    false,
                    providerId(),
                    displayName(),
                    currentModel,
                    secretManager.redact(e.getMessage()),
                    KNOWN_CLOUD_MODELS
            );
        }
    }

    @Override
    public List<String> listModels() throws IOException {
        String apiKey = requireApiKey();
        // 1. Primary OpenAI-compatible GET <baseUrl>/models
        HttpRequest modelsReq = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/models"))
                .timeout(Duration.ofSeconds(Math.min(15, timeoutSeconds)))
                .header("Authorization", "Bearer " + apiKey)
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            TaskCancellation.check();
            HttpResponse<String> resp = httpClient.send(modelsReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (resp.statusCode() == 200) {
                List<String> parsed = parseModelIds(resp.body());
                if (!parsed.isEmpty()) {
                    return parsed;
                }
            } else if (resp.statusCode() == 401 || resp.statusCode() == 403 || resp.statusCode() == 429) {
                throw new IOException(formatHttpStatusError(resp.statusCode(), resp.body()));
            }

            // 2. Fallback to Ollama native /api/tags on origin host if /v1/models returned 404/empty
            String rootOrigin = baseUrl.endsWith("/v1") ? baseUrl.substring(0, baseUrl.length() - 3) : baseUrl;
            HttpRequest tagsReq = HttpRequest.newBuilder()
                    .uri(URI.create(rootOrigin + "/api/tags"))
                    .timeout(Duration.ofSeconds(Math.min(12, timeoutSeconds)))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            TaskCancellation.check();
            HttpResponse<String> tagsResp = httpClient.send(tagsReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (tagsResp.statusCode() == 200) {
                return parseModelIds(tagsResp.body());
            }
            if (tagsResp.statusCode() >= 400) {
                throw new IOException(formatHttpStatusError(tagsResp.statusCode(), tagsResp.body()));
            }
            return List.of();
        } catch (IOException e) {
            throw translateIoException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted while querying Ollama Cloud models", e);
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
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.toJson(payload), StandardCharsets.UTF_8))
                .build();
        try {
            TaskCancellation.check();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (resp.statusCode() >= 400) {
                throw new IOException(formatHttpStatusError(resp.statusCode(), resp.body()));
            }
            JsonNode root = JsonUtil.readTree(resp.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            if (content.isEmpty() && root.has("message")) {
                content = root.path("message").path("content").asText("");
            }
            return new LLMResponse(content, displayName(), currentModel, System.currentTimeMillis() - start, false);
        } catch (IOException e) {
            throw translateIoException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted waiting for Ollama Cloud completion", e);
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
                .header("Accept", "text/event-stream")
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
                    String errBody = new String(body.readAllBytes(), StandardCharsets.UTF_8);
                    throw new IOException(formatHttpStatusError(resp.statusCode(), errBody));
                }
                String line;
                while ((line = reader.readLine()) != null) {
                    TaskCancellation.check();
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith(":")) {
                        continue;
                    }
                    String jsonPayload = trimmed.startsWith("data:") ? trimmed.substring(5).trim() : trimmed;
                    if ("[DONE]".equals(jsonPayload)) {
                        break;
                    }
                    JsonNode chunk;
                    try {
                        chunk = JsonUtil.readTree(jsonPayload);
                    } catch (IOException ignored) {
                        continue;
                    }
                    if (chunk.has("error")) {
                        String errMsg = chunk.path("error").path("message").asText(chunk.path("error").toString());
                        throw new IOException("Ollama Cloud error (" + currentModel + "): " + secretManager.redact(errMsg));
                    }
                    JsonNode choice0 = chunk.path("choices").path(0);
                    String delta = choice0.path("delta").path("content").asText("");
                    if (delta.isEmpty()) {
                        delta = choice0.path("message").path("content").asText("");
                    }
                    if (delta.isEmpty() && chunk.has("message")) {
                        delta = chunk.path("message").path("content").asText("");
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
                throw new IOException("Ollama Cloud returned empty response for model '" + currentModel + "'.");
            }
            TaskCancellation.check();
            return new LLMResponse(fullText.toString(), displayName(), currentModel, System.currentTimeMillis() - start, false);
        } catch (IOException e) {
            throw translateIoException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted streaming from Ollama Cloud", e);
        }
    }

    @Override
    public LLMResponse analyzeImage(String prompt, String base64Png) throws IOException {
        long start = System.currentTimeMillis();
        String apiKey = requireApiKey();

        List<Map<String, Object>> parts = List.of(
                Map.of("type", "text", "text", prompt),
                Map.of("type", "image_url", "image_url", Map.of("url", "data:image/png;base64," + base64Png))
        );
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", currentModel);
        payload.put("messages", List.of(Map.of("role", "user", "content", parts)));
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
                throw new IOException(formatHttpStatusError(resp.statusCode(), resp.body()));
            }
            JsonNode root = JsonUtil.readTree(resp.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            return new LLMResponse(content, displayName(), currentModel, System.currentTimeMillis() - start, false);
        } catch (IOException e) {
            throw translateIoException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted during Ollama Cloud visual analysis", e);
        }
    }

    @Override
    public float[] embed(String text) throws IOException {
        String apiKey = requireApiKey();
        Map<String, Object> payload = Map.of("model", embeddingModel, "input", text);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/embeddings"))
                .timeout(Duration.ofSeconds(Math.min(20, timeoutSeconds)))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.toJson(payload), StandardCharsets.UTF_8))
                .build();
        try {
            TaskCancellation.check();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            TaskCancellation.check();
            if (resp.statusCode() >= 400) {
                throw new IOException(formatHttpStatusError(resp.statusCode(), resp.body()));
            }
            JsonNode arr = JsonUtil.readTree(resp.body()).path("data").path(0).path("embedding");
            if (!arr.isArray() || arr.isEmpty()) {
                throw new IOException("Ollama Cloud returned an empty embedding vector");
            }
            float[] vec = new float[arr.size()];
            for (int i = 0; i < arr.size(); i++) {
                vec[i] = (float) arr.get(i).asDouble();
            }
            return vec;
        } catch (IOException e) {
            throw translateIoException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            throw new IOException("Interrupted requesting Ollama Cloud embeddings", e);
        }
    }

    public List<String> knownCloudModels() {
        return KNOWN_CLOUD_MODELS;
    }

    private List<String> parseModelIds(String jsonBody) throws IOException {
        JsonNode root = JsonUtil.readTree(jsonBody);
        Set<String> ids = new LinkedHashSet<>();
        JsonNode dataArr = root.path("data");
        if (dataArr.isArray()) {
            for (JsonNode item : dataArr) {
                String id = item.path("id").asText("");
                if (!id.isBlank()) {
                    ids.add(id);
                }
            }
        }
        JsonNode modelsArr = root.path("models");
        if (modelsArr.isArray()) {
            for (JsonNode item : modelsArr) {
                String name = item.path("name").asText(item.path("model").asText(""));
                if (!name.isBlank()) {
                    ids.add(name);
                }
            }
        }
        return new ArrayList<>(ids);
    }

    private String requireApiKey() throws IOException {
        return secretManager.resolveSecret(secretKeyRef)
                .orElseThrow(() -> new IOException(
                        "Ollama Cloud API key is missing. Configure your Bearer key in 08 AI Configuration or set " + secretKeyRef + "."));
    }

    private String formatHttpStatusError(int statusCode, String rawBody) {
        String safeBody = secretManager.redact(rawBody == null ? "" : rawBody.trim());
        if (safeBody.length() > 240) {
            safeBody = safeBody.substring(0, 240) + "...";
        }
        return switch (statusCode) {
            case 401 -> "Ollama Cloud authentication failed (HTTP 401 Unauthorized): verify your Bearer API key.";
            case 403 -> "Ollama Cloud access denied (HTTP 403 Forbidden): key lacks permission for model '" + currentModel + "'.";
            case 404 -> "Ollama Cloud endpoint or model not found (HTTP 404): verify model '" + currentModel + "' and URL " + baseUrl + ".";
            case 429 -> "Ollama Cloud rate limit or quota exceeded (HTTP 429 Too Many Requests).";
            default -> "Ollama Cloud HTTP " + statusCode + (safeBody.isBlank() ? "" : ": " + safeBody);
        };
    }

    private IOException translateIoException(IOException e) {
        TaskCancellation.check();
        if (e instanceof HttpTimeoutException) {
            return new IOException("Ollama Cloud request timed out after " + timeoutSeconds + "s (" + baseUrl + ")", e);
        }
        if (e instanceof UnknownHostException || e instanceof ConnectException) {
            return new IOException("Ollama Cloud unreachable at " + baseUrl + " (check internet connectivity): " + e.getMessage(), e);
        }
        return new IOException(secretManager.redact(e.getMessage()), e);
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

    private static int clampTimeout(int seconds) {
        return Math.max(5, Math.min(600, seconds));
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_ENDPOINT;
        }
        String trimmed = raw.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }
}
