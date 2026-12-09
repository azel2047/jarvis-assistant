package com.jarvis.ai;

import com.jarvis.ai.LLMProvider.ChatTurn;
import com.jarvis.ai.LLMProvider.LLMResponse;
import com.jarvis.model.AIMode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AIProviderRoutingTest {

    @Test
    void localModeUsesOnlyLocalProviderAndExplainsWhenUnavailable() throws Exception {
        LLMProvider local = mock(LLMProvider.class);
        when(local.providerId()).thenReturn("ollama-local");
        when(local.displayName()).thenReturn("Ollama (Local)");
        when(local.baseUrl()).thenReturn("http://127.0.0.1:11434");
        when(local.isLocal()).thenReturn(true);
        when(local.generate(anyList(), anyDouble())).thenThrow(new IOException("Connection refused"));

        LLMProvider cloud = mock(LLMProvider.class);
        when(cloud.providerId()).thenReturn("cloud-openai");
        when(cloud.isLocal()).thenReturn(false);

        AIProviderRegistry registry = new AIProviderRegistry(AIMode.LOCAL, true);
        registry.registerProvider(local);
        registry.registerProvider(cloud);

        IOException ex = assertThrows(IOException.class, () ->
                registry.routeAndStream(List.of(new ChatTurn("USER", "Hello")), "Hello", 0.3, null));
        assertTrue(ex.getMessage().contains("Local inference via Ollama is currently unavailable"));
        verify(cloud, never()).generate(anyList(), anyDouble());
    }

    @Test
    void hybridModeNeverSendsPrivacySensitiveQueriesToCloud() throws Exception {
        LLMProvider local = mock(LLMProvider.class);
        when(local.providerId()).thenReturn("ollama-local");
        when(local.displayName()).thenReturn("Ollama (Local)");
        when(local.isLocal()).thenReturn(true);
        when(local.generate(anyList(), anyDouble()))
                .thenReturn(new LLMResponse("Handled locally", "Ollama", "llama3.2", 12, true));

        LLMProvider cloud = mock(LLMProvider.class);
        when(cloud.providerId()).thenReturn("cloud-openai");
        when(cloud.isLocal()).thenReturn(false);

        AIProviderRegistry registry = new AIProviderRegistry(AIMode.HYBRID, true);
        registry.registerProvider(local);
        registry.registerProvider(cloud);

        String sensitive = "Please analyze this confidential bank password config architecture in depth";
        var selection = registry.selectProviderForQuery(sensitive);
        assertEquals(local, selection.primary());
        assertNull(selection.fallback());

        LLMResponse resp = registry.routeAndStream(List.of(new ChatTurn("USER", sensitive)), sensitive, 0.2, null);
        assertEquals("Handled locally", resp.content());
        verify(cloud, never()).generate(anyList(), anyDouble());
    }

    @Test
    void cloudFailureFallsBackToLocalOllamaInHybridAndCloudModes() throws Exception {
        LLMProvider local = mock(LLMProvider.class);
        when(local.providerId()).thenReturn("ollama-local");
        when(local.displayName()).thenReturn("Ollama");
        when(local.isLocal()).thenReturn(true);
        when(local.generate(anyList(), anyDouble()))
                .thenReturn(new LLMResponse("Local fallback succeeded", "Ollama", "llama3.2", 20, true));

        LLMProvider cloud = mock(LLMProvider.class);
        when(cloud.providerId()).thenReturn("cloud-openai");
        when(cloud.displayName()).thenReturn("Cloud AI");
        when(cloud.isLocal()).thenReturn(false);
        when(cloud.generate(anyList(), anyDouble())).thenThrow(new IOException("HTTP 503 Service Unavailable"));

        AIProviderRegistry registry = new AIProviderRegistry(AIMode.CLOUD, true);
        registry.registerProvider(local);
        registry.registerProvider(cloud);

        LLMResponse resp = registry.routeAndStream(List.of(new ChatTurn("USER", "Explain Java 21")), "Explain Java 21", 0.3, null);
        assertEquals("Local fallback succeeded", resp.content());
        assertTrue(resp.fromLocal());
    }
}
