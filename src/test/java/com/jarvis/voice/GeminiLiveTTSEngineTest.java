package com.jarvis.voice;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.security.SecretManager;
import com.jarvis.util.JsonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GeminiLiveTTSEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void unavailableWithoutApiKeyAndDoesNotCallSidecar() throws Exception {
        VoiceSidecarClient sidecar = mock(VoiceSidecarClient.class);
        SecretManager secrets = new SecretManager(tempDir.resolve("vault.json"), null);
        GeminiLiveTTSEngine engine = new GeminiLiveTTSEngine(
                sidecar, secrets, GeminiLiveTTSEngine.DEFAULT_MODEL, "Fenrir", null, 15
        );

        assertFalse(engine.isAvailable());
        verifyNoInteractions(sidecar);
    }

    @Test
    void speaksAndStopsThroughSidecarWhenAvailable() throws Exception {
        VoiceSidecarClient sidecar = mock(VoiceSidecarClient.class);
        SecretManager secrets = new SecretManager(tempDir.resolve("vault.json"), null);
        secrets.storeSecret(GeminiLiveTTSEngine.SECRET_KEY_NAME, "test-gemini-key");

        JsonNode healthOk = JsonUtil.readTree("{\"ok\":true,\"geminiLive\":true}");
        JsonNode speakOk = JsonUtil.readTree("{\"ok\":true,\"success\":true,\"interrupted\":false,\"sample_rate\":24000}");
        when(sidecar.sendRequest(eq("health"), anyMap(), anyLong())).thenReturn(healthOk);
        when(sidecar.sendRequest(eq("gemini_tts_speak"), anyMap(), anyLong())).thenReturn(speakOk);

        GeminiLiveTTSEngine engine = new GeminiLiveTTSEngine(
                sidecar, secrets, "gemini-2.5-flash-native-audio-preview-12-2025", "Fenrir", null, 15
        );

        assertTrue(engine.isAvailable());
        assertTrue(engine.speakChunk("Halo Jarvis.", "default", 1.0, 0.85));
        verify(sidecar).sendRequest(eq("gemini_tts_speak"), argThat(params ->
                "Fenrir".equals(params.get("voice"))
                        && "gemini-2.5-flash-native-audio-preview-12-2025".equals(params.get("model"))
                        && "Halo Jarvis.".equals(params.get("text"))
        ), anyLong());
    }

    @Test
    void registryFallsBackToLocalEngineWhenGeminiLiveFails() {
        TTSRegistry registry = new TTSRegistry();
        List<String> spokenBy = new ArrayList<>();

        TextToSpeechEngine failingGemini = new TextToSpeechEngine() {
            @Override public String engineId() { return GeminiLiveTTSEngine.ENGINE_ID; }
            @Override public String displayName() { return "Gemini Live"; }
            @Override public boolean isAvailable() { return true; }
            @Override public List<String> listVoices() { return List.of("Fenrir"); }
            @Override public boolean speakChunk(String text, String voice, double speed, double volume) { return false; }
            @Override public void stopSpeaking() {}
            @Override public boolean isSpeaking() { return false; }
        };

        TextToSpeechEngine localFallback = new TextToSpeechEngine() {
            private final AtomicBoolean active = new AtomicBoolean(false);
            @Override public String engineId() { return "macos-say"; }
            @Override public String displayName() { return "macOS Say"; }
            @Override public boolean isAvailable() { return true; }
            @Override public List<String> listVoices() { return List.of("Damayanti"); }
            @Override public boolean speakChunk(String text, String voice, double speed, double volume) {
                active.set(true);
                spokenBy.add(text);
                active.set(false);
                return true;
            }
            @Override public void stopSpeaking() { active.set(false); }
            @Override public boolean isSpeaking() { return active.get(); }
        };

        registry.register(failingGemini);
        registry.register(localFallback);
        registry.setPreferredEngineId("auto");

        assertTrue(registry.speakStreamingSentences("Sistem aktif. Siap menerima perintah.", null));
        assertEquals(List.of("Sistem aktif.", "Siap menerima perintah."), spokenBy);

        // When explicitly pinned to gemini-live, must NEVER fall back to macos-say
        spokenBy.clear();
        registry.setPreferredEngineId(GeminiLiveTTSEngine.ENGINE_ID);
        assertFalse(registry.speakStreamingSentences("Jangan pakai suara bawaan Mac.", null));
        assertTrue(spokenBy.isEmpty());
    }

    @Test
    void pythonSidecarHealthReportsGeminiLiveField() throws Exception {
        try (VoiceSidecarClient sidecar = new VoiceSidecarClient(Path.of("voice-engine/jarvis_voice_daemon.py"))) {
            JsonNode health = sidecar.sendRequest("health", Map.of(), 5);
            assertTrue(health.path("ok").asBoolean(false));
            assertTrue(health.has("geminiLive"));
            assertTrue(health.has("geminiLiveMessage"));
        }
    }

    @Test
    void geminiSttEngineReturnsNormalizedTextAndBacksOffOnFailure() throws Exception {
        VoiceSidecarClient sidecar = mock(VoiceSidecarClient.class);
        SecretManager secrets = new SecretManager(tempDir.resolve("vault.json"), null);
        secrets.storeSecret(GeminiLiveTTSEngine.SECRET_KEY_NAME, "test-gemini-key");
        Path wav = tempDir.resolve("u.wav");
        java.nio.file.Files.write(wav, new byte[]{1, 2, 3});

        when(sidecar.sendRequest(eq("gemini_transcribe"), anyMap(), anyLong()))
                .thenReturn(JsonUtil.readTree("{\"ok\":true,\"success\":true,\"text\":\"Apa itu hati ML?\"}"));
        GeminiSttEngine stt = new GeminiSttEngine(sidecar, secrets, true, null, 12);
        assertTrue(stt.isReady());
        var res = stt.transcribe(wav, "auto");
        assertTrue(res.success());
        assertEquals("Apa itu HTML?", res.text());

        when(sidecar.sendRequest(eq("gemini_transcribe"), anyMap(), anyLong()))
                .thenReturn(JsonUtil.readTree("{\"ok\":false,\"error\":\"HTTP 503\"}"));
        assertFalse(stt.transcribe(wav, "id").success());
        assertFalse(stt.isReady(), "must back off briefly after a failure so local whisper takes over");

        GeminiSttEngine disabled = new GeminiSttEngine(sidecar, secrets, false, null, 12);
        assertFalse(disabled.isReady());
    }

    @Test
    void wakeWordExtractorStripsRepeatedWakeCallsAndWhisperNoiseTags() {
        assertEquals("", VoiceEngineService.extractCommandAfterWake("Halo Jarvis. Halo Jarvis.").orElse("FAIL"));
        assertEquals("", VoiceEngineService.extractCommandAfterWake("Halo Jarvis! Jarvis!").orElse("FAIL"));
        assertEquals("", VoiceEngineService.extractCommandAfterWake("Halo darpis").orElse("FAIL"));
        assertEquals("", VoiceEngineService.extractCommandAfterWake("Yo, Hello, Jervis.").orElse("FAIL"));
        assertEquals("", VoiceEngineService.extractCommandAfterWake("Alah Jarrvis").orElse("FAIL"));
        assertEquals("", VoiceEngineService.extractCommandAfterWake("Yarvis.").orElse("FAIL"));
        assertEquals("buka Chrome", VoiceEngineService.extractCommandAfterWake("Halo Jar-Pis, buka Chrome").orElse("FAIL"));
        assertTrue(VoiceEngineService.extractCommandAfterWake("Kirim WhatsApp ke Love").isEmpty());

        assertEquals("", WhisperCppEngine.cleanTranscript("[MUSIK]"));
        assertEquals("", WhisperCppEngine.cleanTranscript("WhatsApp, Google Chrome, Google Chrome, Google Chrome"));
        assertEquals("", WhisperCppEngine.cleanTranscript("YouTube, Google Chrome, Google Chrome, Google Chrome"));
        assertEquals("Halo Jarbe!", WhisperCppEngine.cleanTranscript("[Semai ke depan] Halo Jarbe!"));

        // Technical acronym phonetic normalization ("hati ML" -> "HTML", "SKL" -> "SQL", etc.)
        assertEquals("Apa itu HTML?", WhisperCppEngine.cleanTranscript("Apa itu hati ML?"));
        assertEquals("Jelaskan API dan SQL.", WhisperCppEngine.cleanTranscript("Jelaskan api dan SKL."));
        assertEquals("Apa bedanya HTTP dan HTTPS?", WhisperCppEngine.cleanTranscript("Apa bedanya ha te te pe dan ha te te pe es?"));
        assertEquals("Belajar CSS, Docker, dan Laravel.", WhisperCppEngine.cleanTranscript("Belajar ce es es, doker, dan larafel."));
    }

    @Test
    void directedUtteranceGateAllowsRealQuestionsWithoutWakeWordAndRejectsAmbientChatter() {
        // Direct near-field questions & commands pass without "Halo Jarvis"
        assertTrue(VoiceEngineService.isDirectedUtterance("Apa itu HTML?", 0.08));
        assertTrue(VoiceEngineService.isDirectedUtterance("Jelaskan bedanya API dan SQL", 0.09));
        assertTrue(VoiceEngineService.isDirectedUtterance("Buka Chrome", 0.07));
        assertTrue(VoiceEngineService.isDirectedUtterance("Kirim WA ke Gilang bilang halo", 0.08));
        assertTrue(VoiceEngineService.isDirectedUtterance("Putar musik", 0.07));

        assertTrue(VoiceEngineService.isDirectedUtterance("Kirim ke Aldo, lagi di mana?", 0.08));
        assertFalse(VoiceEngineService.isDirectedUtterance("Kira muka aldo?", 0.08));

        // Distant/ambient low-RMS speech rejected even if words match
        assertFalse(VoiceEngineService.isDirectedUtterance("Apa itu HTML?", 0.035));

        // Random ambient/side conversations rejected even at high RMS
        assertFalse(VoiceEngineService.isDirectedUtterance("Saya mau nonton", 0.10));
        assertFalse(VoiceEngineService.isDirectedUtterance("Dengar itu.", 0.09));
        assertFalse(VoiceEngineService.isDirectedUtterance("Hah, lagi ngajar ngoding mentar lagi balik.", 0.10));
        assertFalse(VoiceEngineService.isDirectedUtterance("Kita pandasinya.", 0.09));

        // Pure stop/barge-in commands recognized
        assertTrue(VoiceEngineService.isStopOnlyCommand("stop"));
        assertTrue(VoiceEngineService.isStopOnlyCommand("Diam dulu!"));
        assertTrue(VoiceEngineService.isStopOnlyCommand("Berhenti Jarvis."));
        assertFalse(VoiceEngineService.isStopOnlyCommand("Stop musik"));
    }
}
