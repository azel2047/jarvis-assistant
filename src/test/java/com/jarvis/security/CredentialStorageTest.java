package com.jarvis.security;

import com.jarvis.config.SecureConfigurationService;
import com.jarvis.util.OSDetector;
import com.jarvis.util.OSPlatform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class CredentialStorageTest {

    static class Fake implements NativeCredentialBackend {
        final Map<String, String> m = new HashMap<>();
        boolean up = true;
        public String backendName() { return "Fake"; }
        public boolean isAvailable() { return up; }
        public boolean store(String k, String s) { if (!up) return false; m.put(k, s); return true; }
        public Optional<String> retrieve(String k) { return up ? Optional.ofNullable(m.get(k)) : Optional.empty(); }
        public boolean delete(String k) { return m.remove(k) != null; }
    }

    @TempDir Path tmp;

    @Test
    void nativeBackendIsUsedFirstAndVaultStaysEmpty() throws Exception {
        Fake f = new Fake();
        Path vault = tmp.resolve("vault.enc.json");
        SecretManager sm = new SecretManager(vault, f);
        sm.storeSecret("JARVIS_TEST_NATIVE_REF", "super-secret-value-123");
        assertEquals("super-secret-value-123", f.m.get("JARVIS_TEST_NATIVE_REF"));
        assertEquals(Optional.of("super-secret-value-123"), sm.resolveSecret("JARVIS_TEST_NATIVE_REF"));
        assertTrue(!Files.exists(vault) || !Files.readString(vault).contains("super-secret-value-123"));
    }

    @Test
    void aesFallbackWhenNativeUnavailableAndCiphertextOnDisk() throws Exception {
        Fake f = new Fake();
        f.up = false;
        Path vault = tmp.resolve("vault.enc.json");
        SecretManager sm = new SecretManager(vault, f);
        sm.storeSecret("JARVIS_TEST_AES_REF", "plain-needle-987654");
        assertEquals(Optional.of("plain-needle-987654"), sm.resolveSecret("JARVIS_TEST_AES_REF"));
        assertFalse(Files.readString(vault).contains("plain-needle-987654"));
        assertFalse(sm.isNativeKeyringAvailable());
    }

    @Test
    void redactionCoversCommonTokenShapes() {
        SecretManager sm = new SecretManager(tmp.resolve("v.json"), new Fake());
        String out = sm.redact("Authorization: Bearer abcdef1234567890XYZ key=ollama_abcdef1234567890 sk-abcdefghijklmnop1234 https://user:pw@host/x");
        assertFalse(out.contains("abcdef1234567890XYZ"));
        assertFalse(out.contains("ollama_abcdef1234567890"));
        assertFalse(out.contains("sk-abcdefghijklmnop1234"));
        assertFalse(out.contains("user:pw@"));
    }

    @Test
    void sensitiveKeyNamesDetected() {
        assertTrue(SecureConfigurationService.isSensitiveKeyName("jarvis.ai.cloud.apiKey"));
        assertTrue(SecureConfigurationService.isSensitiveKeyName("jarvis.db.password"));
        assertFalse(SecureConfigurationService.isSensitiveKeyName("jarvis.ai.cloud.baseUrl"));
    }

    @Test
    void platformBackendsAreSelectedPerOs() {
        assertTrue(NativeCredentialBackend.forPlatform(OSPlatform.MACOS).backendName().toLowerCase().contains("keychain"));
        assertTrue(NativeCredentialBackend.forPlatform(OSPlatform.WINDOWS).backendName().toLowerCase().contains("credential"));
        assertNotNull(NativeCredentialBackend.forPlatform(OSPlatform.LINUX));
        // Must not throw on any host, even when the keyring is unavailable.
        assertDoesNotThrow(() -> NativeCredentialBackend.forCurrentOS().isAvailable());
    }

    @Test
    void osProfileIsReported() {
        assertFalse(OSDetector.platformProfile().isBlank());
        assertFalse(OSDetector.architecture().isBlank());
    }
}
