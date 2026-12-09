package com.jarvis.ai;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;

public interface LLMProvider {

    record ChatTurn(String role, String content) {
    }

    record LLMResponse(
            String content,
            String providerName,
            String modelName,
            long latencyMs,
            boolean fromLocal
    ) {
    }

    record ProviderHealth(
            boolean online,
            String providerId,
            String displayName,
            String activeModel,
            String statusMessage,
            List<String> availableModels
    ) {
    }

    String providerId();

    String displayName();

    String currentModel();

    void setCurrentModel(String model);

    String baseUrl();

    void setBaseUrl(String baseUrl);

    boolean isLocal();

    ProviderHealth checkHealth();

    List<String> listModels() throws IOException;

    LLMResponse generate(List<ChatTurn> messages, double temperature) throws IOException;

    LLMResponse streamGenerate(List<ChatTurn> messages, double temperature, Consumer<String> tokenCallback) throws IOException;

    LLMResponse analyzeImage(String prompt, String base64Png) throws IOException;

    float[] embed(String text) throws IOException;
}
