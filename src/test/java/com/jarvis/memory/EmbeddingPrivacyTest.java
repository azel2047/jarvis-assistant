package com.jarvis.memory;

import com.jarvis.ai.AIProviderRegistry;
import com.jarvis.ai.LLMProvider;
import com.jarvis.model.AIMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EmbeddingPrivacyTest {

    @ParameterizedTest
    @ValueSource(strings = {"missing", "failure", "empty", "null", "success"})
    void localModeNeverUsesCloudEvenWhenHybridCloudFlagIsEnabled(String localState) throws Exception {
        AIProviderRegistry registry = new AIProviderRegistry(AIMode.LOCAL, true);
        LLMProvider cloud = provider("cloud", false);
        registry.registerProvider(cloud);
        String text = "Public project notes";
        if (!localState.equals("missing")) {
            LLMProvider local = provider("local", true);
            registry.registerProvider(local);
            switch (localState) {
                case "failure" -> when(local.embed(text)).thenThrow(new IOException("Offline"));
                case "empty" -> when(local.embed(text)).thenReturn(new float[0]);
                case "success" -> when(local.embed(text)).thenReturn(new float[]{3, 4});
            }
        }

        var result = new EmbeddingService(registry).embed(text);

        assertEquals(localState.equals("success") ? "ollama-embed" : "local-ngram-256", result.modelName());
        assertEquals(localState.equals("success") ? 2 : 256, result.vector().length);
        double norm = 0;
        for (float value : result.vector()) {
            norm += value * value;
        }
        assertEquals(1.0, norm, 0.00001);
        verify(cloud, never()).embed(anyString());
    }

    @ParameterizedTest
    @EnumSource(value = AIMode.class, names = {"HYBRID", "CLOUD"})
    void allowedNonLocalModesRetainCloudEmbeddingFallback(AIMode mode) throws Exception {
        AIProviderRegistry registry = new AIProviderRegistry(mode, true);
        LLMProvider local = provider("local", true);
        LLMProvider cloud = provider("cloud", false);
        registry.registerProvider(local);
        registry.registerProvider(cloud);
        when(local.embed(anyString())).thenThrow(new IOException("Offline"));
        when(cloud.embed(anyString())).thenReturn(new float[]{3, 4});

        var result = new EmbeddingService(registry).embed("Public project notes");

        assertEquals("cloud-embed", result.modelName());
        assertArrayEquals(new float[]{0.6f, 0.8f}, result.vector(), 0.00001f);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void hybridCloudEmbeddingStillRequiresPermissionAndNonSensitiveText(boolean allowCloud) throws Exception {
        AIProviderRegistry registry = new AIProviderRegistry(AIMode.HYBRID, allowCloud);
        LLMProvider cloud = provider("cloud", false);
        registry.registerProvider(cloud);

        var result = new EmbeddingService(registry).embed(allowCloud ? "private notes" : "Public notes");

        assertEquals("local-ngram-256", result.modelName());
        verify(cloud, never()).embed(anyString());
    }

    private LLMProvider provider(String id, boolean local) {
        LLMProvider provider = mock(LLMProvider.class);
        when(provider.providerId()).thenReturn(id);
        when(provider.isLocal()).thenReturn(local);
        return provider;
    }
}
