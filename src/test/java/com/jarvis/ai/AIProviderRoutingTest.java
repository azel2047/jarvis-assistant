package com.jarvis.ai;

import com.jarvis.ai.LLMProvider.ChatTurn;
import com.jarvis.ai.LLMProvider.LLMResponse;
import com.jarvis.model.AIMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.EnumSource;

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

    @ParameterizedTest
    @ValueSource(strings = {"SYSTEM", "USER", "ASSISTANT", "TOOL"})
    void hybridChecksEveryTurnBeforeSelectingCloud(String role) throws Exception {
        LLMProvider local = provider("local", true);
        LLMProvider cloud = provider("cloud", false);
        AIProviderRegistry registry = registry(AIMode.HYBRID, local, cloud);
        LLMResponse expected = new LLMResponse("Local", "local", "test", 0, true);
        when(local.generate(anyList(), anyDouble())).thenReturn(expected);
        String question = "Analyze in depth this architecture";
        List<ChatTurn> turns = List.of(new ChatTurn(role, "confidential project notes"), new ChatTurn("USER", question));

        assertSame(expected, registry.routeAndStream(turns, question, 0.2, null));

        verify(local).generate(eq(turns), eq(0.2));
        verify(cloud, never()).generate(anyList(), anyDouble());
        verify(cloud, never()).streamGenerate(anyList(), anyDouble(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sensitiveContextNeverFallsBackToCloud(boolean streaming) throws Exception {
        LLMProvider local = provider("local", true);
        LLMProvider cloud = provider("cloud", false);
        AIProviderRegistry registry = registry(AIMode.HYBRID, local, cloud);
        when(local.generate(anyList(), anyDouble())).thenThrow(new IOException("Offline"));
        when(local.streamGenerate(anyList(), anyDouble(), any())).thenThrow(new IOException("Offline"));
        List<ChatTurn> turns = List.of(new ChatTurn("TOOL", "password from tool output"), new ChatTurn("USER", "Continue"));

        assertThrows(IOException.class, () -> registry.routeAndStream(turns, "Continue", 0.2, streaming ? token -> { } : null));

        verify(cloud, never()).generate(anyList(), anyDouble());
        verify(cloud, never()).streamGenerate(anyList(), anyDouble(), any());
    }

    @Test
    void sensitiveContextWithoutLocalProviderFailsClosed() throws Exception {
        LLMProvider cloud = provider("cloud", false);
        AIProviderRegistry registry = new AIProviderRegistry(AIMode.HYBRID, true);
        registry.registerProvider(cloud);

        assertThrows(IOException.class, () -> registry.routeAndStream(
                List.of(new ChatTurn("SYSTEM", "private memory")), "Analyze in depth", 0.2, null));
        verify(cloud, never()).generate(anyList(), anyDouble());
    }

    @Test
    void harmlessLongContextDoesNotChangeQueryComplexityRouting() throws Exception {
        LLMProvider local = provider("local", true);
        LLMProvider cloud = provider("cloud", false);
        AIProviderRegistry registry = registry(AIMode.HYBRID, local, cloud);
        when(local.generate(anyList(), anyDouble())).thenThrow(new IOException("Offline"));
        LLMResponse expected = new LLMResponse("Cloud fallback", "cloud", "test", 0, false);
        when(cloud.generate(anyList(), anyDouble())).thenReturn(expected);
        List<ChatTurn> turns = List.of(new ChatTurn("SYSTEM", "Public context. ".repeat(40)), new ChatTurn("USER", "Hello"));

        assertSame(expected, registry.routeAndStream(turns, "Hello", 0.2, null));
        var order = inOrder(local, cloud);
        order.verify(local).generate(eq(turns), eq(0.2));
        order.verify(cloud).generate(eq(turns), eq(0.2));
    }

    @Test
    void cloudModeKeepsExplicitCloudSelectionForSensitiveContext() throws Exception {
        LLMProvider local = provider("local", true);
        LLMProvider cloud = provider("cloud", false);
        AIProviderRegistry registry = registry(AIMode.CLOUD, local, cloud);
        registry.routeAndStream(List.of(new ChatTurn("SYSTEM", "private memory")), "Hello", 0.2, null);
        verify(cloud).generate(anyList(), eq(0.2));
        verify(local, never()).generate(anyList(), anyDouble());
    }

    @Test
    void cloudProviderCannotOccupyLocalSlot() {
        AIProviderRegistry registry = new AIProviderRegistry(AIMode.LOCAL, true);
        registry.registerProvider(provider("ollama-local", false));
        assertNull(registry.localProvider());
        assertNull(registry.selectProviderForQuery("Hello").primary());
    }

    private LLMProvider provider(String id, boolean local) {
        LLMProvider provider = mock(LLMProvider.class);
        when(provider.providerId()).thenReturn(id);
        when(provider.isLocal()).thenReturn(local);
        return provider;
    }

    private AIProviderRegistry registry(AIMode mode, LLMProvider local, LLMProvider cloud) {
        AIProviderRegistry registry = new AIProviderRegistry(mode, true);
        registry.registerProvider(local);
        registry.registerProvider(cloud);
        return registry;
    }

    @ParameterizedTest
    @EnumSource(value = AIMode.class, names = {"CLOUD", "HYBRID"})
    void cloudFailureFallsBackToLocalOllamaInHybridAndCloudModes(AIMode mode) throws Exception {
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

        AIProviderRegistry registry = new AIProviderRegistry(mode, true);
        registry.registerProvider(local);
        registry.registerProvider(cloud);

        String question = "Analyze in depth Java 21";
        LLMResponse resp = registry.routeAndStream(List.of(new ChatTurn("USER", question)), question, 0.3, null);
        assertEquals("Local fallback succeeded", resp.content());
        assertTrue(resp.fromLocal());
        verify(cloud).generate(anyList(), eq(0.3));
        verify(local).generate(anyList(), eq(0.3));
    }
}
