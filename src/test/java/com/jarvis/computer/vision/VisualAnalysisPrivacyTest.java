package com.jarvis.computer.vision;

import com.jarvis.ai.AIProviderRegistry;
import com.jarvis.ai.LLMProvider;
import com.jarvis.computer.vision.ScreenContextService.ScreenContextSnapshot;
import com.jarvis.model.AIMode;
import com.jarvis.security.PromptInjectionGuard;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VisualAnalysisPrivacyTest {

    private final ScreenContextSnapshot snapshot = new ScreenContextSnapshot(
            true, "Private application", 800, 600,
            "PostgreSQL connection refused", "synthetic-image-payload", null, "Test snapshot");

    @ParameterizedTest
    @EnumSource(AIMode.class)
    void everyModeUsesLocalImageAnalysisForScreenAndFile(AIMode mode) throws Exception {
        AIProviderRegistry registry = new AIProviderRegistry(mode, true);
        LLMProvider local = provider("local", true);
        LLMProvider cloud = provider("cloud", false);
        registry.registerProvider(local);
        registry.registerProvider(cloud);
        when(local.analyzeImage(anyString(), anyString()))
                .thenReturn(new LLMProvider.LLMResponse("Local diagnosis", "local", "test", 0, true));
        ScreenContextService context = new ScreenContextService(null, null, null) {
            @Override
            public ScreenContextSnapshot captureAndInspect(boolean saveScreenshot, String actor) {
                return snapshot;
            }

            @Override
            public ScreenContextSnapshot inspectExistingImage(Path imagePath) {
                return snapshot;
            }
        };
        Path image = Path.of("synthetic.png");
        VisualAnalysisService service = new VisualAnalysisService(context, registry, new PromptInjectionGuard());

        assertEquals("Local diagnosis", service.analyzeLiveScreen("Analyze in depth", false, "TEST"));
        assertEquals("Local diagnosis", service.analyzeImageFile(image, "Analyze in depth"));

        verify(local, times(2)).analyzeImage(contains(snapshot.ocrText()), eq(snapshot.base64Png()));
        verify(cloud, never()).analyzeImage(anyString(), anyString());
    }

    @ParameterizedTest
    @EnumSource(AIMode.class)
    void failedLocalVisionFallsBackToLocalOcrNotCloud(AIMode mode) throws Exception {
        AIProviderRegistry registry = new AIProviderRegistry(mode, true);
        LLMProvider local = provider("local", true);
        LLMProvider cloud = provider("cloud", false);
        registry.registerProvider(local);
        registry.registerProvider(cloud);
        when(local.analyzeImage(anyString(), anyString())).thenThrow(new IOException("No vision model"));

        String result = new VisualAnalysisService(null, registry, new PromptInjectionGuard())
                .analyzeSnapshot(snapshot, "Analyze in depth");

        assertTrue(result.contains("local-only"));
        assertTrue(result.contains("separate image-cloud consent is not configured"));
        assertTrue(result.contains("database connection failure"));
        verify(local).analyzeImage(anyString(), eq(snapshot.base64Png()));
        verify(cloud, never()).analyzeImage(anyString(), anyString());
    }

    @ParameterizedTest
    @EnumSource(AIMode.class)
    void missingLocalVisionDoesNotUseCloud(AIMode mode) throws Exception {
        AIProviderRegistry registry = new AIProviderRegistry(mode, true);
        LLMProvider cloud = provider("cloud", false);
        registry.registerProvider(cloud);

        String result = new VisualAnalysisService(null, registry, new PromptInjectionGuard())
                .analyzeSnapshot(snapshot, "Analyze in depth");

        assertTrue(result.contains("local-only"));
        assertTrue(result.contains("database connection failure"));
        verify(cloud, never()).analyzeImage(anyString(), anyString());
    }

    private LLMProvider provider(String id, boolean local) {
        LLMProvider provider = mock(LLMProvider.class);
        when(provider.providerId()).thenReturn(id);
        when(provider.isLocal()).thenReturn(local);
        return provider;
    }
}
