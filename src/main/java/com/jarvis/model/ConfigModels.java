package com.jarvis.model;

import java.time.OffsetDateTime;

public final class ConfigModels {

    private ConfigModels() {
    }

    public record RegisteredApp(
            long id,
            long userId,
            String appName,
            String aliasKeywords,
            String executablePath,
            String arguments,
            String osPlatform,
            boolean favorite,
            OffsetDateTime createdAt
    ) {
    }

    public record AIProviderConfig(
            long id,
            String providerId,
            String displayName,
            String providerType,
            String baseUrl,
            String defaultModel,
            String visionModel,
            String embeddingModel,
            String secretKeyRef,
            boolean enabled,
            int timeoutSeconds
    ) {
    }

    public record VoiceSettings(
            long id,
            long userId,
            String wakePhrase,
            double wakeSensitivity,
            boolean alwaysListening,
            String sttLanguage,
            int maxRecordSeconds,
            String ttsEngine,
            String ttsVoice,
            double ttsSpeed,
            double ttsVolume,
            boolean retainAudio
    ) {
    }

    public record DeviceSettings(
            long id,
            long userId,
            String microphoneDeviceName,
            String speakerDeviceName,
            boolean screenCaptureIndicator,
            boolean minimizeToTray,
            boolean launchOnStartup,
            String quickCommandShortcut
    ) {
    }
}
