package com.jarvis.security;

import com.jarvis.util.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Production credential manager prioritizing native OS credential storage:
 * 1. OS Environment Variables
 * 2. Native OS Keyring (macOS Keychain, Windows Credential Manager, Linux Secret Service / libsecret)
 * 3. AES-256-GCM Local Encrypted Vault Fallback (when running in a headless/container session without an active OS keyring)
 *
 * Never logs, exposes, or persists plaintext credentials, and automatically redacts secrets across logs, DB audit entries, and UI output.
 */
public class SecretManager {

    private static final Logger log = LoggerFactory.getLogger(SecretManager.class);
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int PBKDF2_ITERATIONS = 120_000;

    private static final Pattern GENERIC_API_KEY_PATTERN = Pattern.compile(
            "(?i)(sk-[a-zA-Z0-9_\\-]{14,}|ollama_[a-zA-Z0-9_\\-]{14,}|ghp_[a-zA-Z0-9]{20,}|xox[baprs]-[a-zA-Z0-9\\-]{14,}|Bearer\\s+[a-zA-Z0-9._\\-]{12,}|Basic\\s+[a-zA-Z0-9+/=]{12,}|(?:api[_-]?key|token|password|secret|authorization)\\s*[:=]\\s*['\"]?[a-zA-Z0-9._\\-/+=]{8,}['\"]?)"
    );

    private static final Pattern URL_BASIC_AUTH_PATTERN = Pattern.compile("(?i)(https?://)([^/:\\s]+:[^@\\s]+)@");

    private final Path vaultPath;
    private final SecretKey masterKey;
    private final NativeCredentialBackend nativeBackend;
    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, String> encryptedEntries = new ConcurrentHashMap<>();
    private final Set<String> activeSecretFingerprints = ConcurrentHashMap.newKeySet();

    public SecretManager() {
        this(
                Path.of(System.getProperty("user.home", "."), ".jarvis", "security", "vault.enc.json"),
                NativeCredentialBackend.forCurrentOS()
        );
    }

    public SecretManager(Path vaultPath) {
        this(vaultPath, NativeCredentialBackend.forCurrentOS());
    }

    public SecretManager(Path vaultPath, NativeCredentialBackend nativeBackend) {
        this.vaultPath = vaultPath;
        this.nativeBackend = nativeBackend;
        this.masterKey = deriveMasterKey(vaultPath.getParent());
        loadVault();
    }

    public boolean isNativeKeyringAvailable() {
        return nativeBackend != null && nativeBackend.isAvailable();
    }

    public String activeStorageBackendDescription() {
        if (isNativeKeyringAvailable()) {
            return nativeBackend.backendName() + " (Native OS Keyring)";
        }
        String nativeName = nativeBackend != null ? nativeBackend.backendName() : "OS Keyring";
        return "AES-256-GCM Local Vault (Fallback — " + nativeName + " session unavailable)";
    }

    public void storeSecret(String keyRef, String rawSecret) {
        if (keyRef == null || keyRef.isBlank()) {
            throw new IllegalArgumentException("Secret reference name must not be empty");
        }
        if (rawSecret == null || rawSecret.isBlank()) {
            deleteSecret(keyRef);
            return;
        }
        String trimmed = rawSecret.trim();
        if (trimmed.length() >= 6) {
            activeSecretFingerprints.add(trimmed);
        }

        // 1. Prioritize Native OS Keychain / Credential Manager / Secret Service
        if (nativeBackend != null && nativeBackend.isAvailable() && nativeBackend.store(keyRef, trimmed)) {
            // Remove any legacy copy from fallback AES vault if native store succeeded
            if (encryptedEntries.remove(keyRef) != null) {
                persistVault();
            }
            log.info("Stored credential '{}' in native {}", keyRef, nativeBackend.backendName());
            return;
        }

        // 2. Fallback to local AES-256-GCM vault
        String ciphertext = encrypt(trimmed);
        encryptedEntries.put(keyRef, ciphertext);
        persistVault();
        log.info("Stored encrypted credential '{}' in AES-256-GCM fallback vault", keyRef);
    }

    public Optional<String> resolveSecret(String keyRef) {
        if (keyRef == null || keyRef.isBlank()) {
            return Optional.empty();
        }
        // 1. Direct environment variable matching keyRef
        String envVal = System.getenv(keyRef);
        if (envVal != null && !envVal.isBlank()) {
            registerFingerprint(envVal.trim());
            return Optional.of(envVal.trim());
        }
        // Standard alias environment variables
        if ("JARVIS_OLLAMA_CLOUD_API_KEY".equals(keyRef)) {
            String ollamaEnv = System.getenv("OLLAMA_API_KEY");
            if (ollamaEnv != null && !ollamaEnv.isBlank()) {
                registerFingerprint(ollamaEnv.trim());
                return Optional.of(ollamaEnv.trim());
            }
        }
        if ("JARVIS_CLOUD_API_KEY".equals(keyRef)) {
            String openAiEnv = System.getenv("OPENAI_API_KEY");
            if (openAiEnv != null && !openAiEnv.isBlank()) {
                registerFingerprint(openAiEnv.trim());
                return Optional.of(openAiEnv.trim());
            }
        }

        // 2. Native OS Keyring lookup
        if (nativeBackend != null && nativeBackend.isAvailable()) {
            Optional<String> fromNative = nativeBackend.retrieve(keyRef);
            if (fromNative.isPresent() && !fromNative.get().isBlank()) {
                registerFingerprint(fromNative.get());
                return fromNative;
            }
        }

        // 3. Decrypt from AES-256-GCM fallback vault
        String ciphertext = encryptedEntries.get(keyRef);
        if (ciphertext == null) {
            return Optional.empty();
        }
        try {
            String plain = decrypt(ciphertext);
            registerFingerprint(plain);
            return Optional.of(plain);
        } catch (Exception e) {
            log.warn("Unable to decrypt secret '{}' from fallback vault", keyRef);
            return Optional.empty();
        }
    }

    public boolean hasSecret(String keyRef) {
        return resolveSecret(keyRef).isPresent();
    }

    public void deleteSecret(String keyRef) {
        if (keyRef == null || keyRef.isBlank()) {
            return;
        }
        if (nativeBackend != null && nativeBackend.isAvailable()) {
            nativeBackend.delete(keyRef);
        }
        if (encryptedEntries.remove(keyRef) != null) {
            persistVault();
        }
    }

    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String redacted = text;
        for (String secret : activeSecretFingerprints) {
            if (secret.length() >= 6 && redacted.contains(secret)) {
                redacted = redacted.replace(secret, "[REDACTED_SECRET]");
            }
        }
        redacted = URL_BASIC_AUTH_PATTERN.matcher(redacted).replaceAll("$1[REDACTED_URL_AUTH]@");
        redacted = GENERIC_API_KEY_PATTERN.matcher(redacted).replaceAll("[REDACTED_CREDENTIAL]");
        return redacted;
    }

    private void registerFingerprint(String secret) {
        if (secret != null && secret.length() >= 6) {
            activeSecretFingerprints.add(secret);
        }
    }

    private String encrypt(String plaintext) {
        try {
            byte[] iv = new byte[GCM_IV_LENGTH];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, masterKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Encryption failure in SecretManager", e);
        }
    }

    private String decrypt(String encoded) {
        try {
            byte[] combined = Base64.getDecoder().decode(encoded);
            byte[] iv = new byte[GCM_IV_LENGTH];
            byte[] ciphertext = new byte[combined.length - GCM_IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH);
            System.arraycopy(combined, GCM_IV_LENGTH, ciphertext, 0, ciphertext.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, masterKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plain = cipher.doFinal(ciphertext);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Decryption failure in SecretManager", e);
        }
    }

    private SecretKey deriveMasterKey(Path securityDir) {
        try {
            if (securityDir != null) {
                Files.createDirectories(securityDir);
            }
            Path keyMaterialFile = (securityDir != null ? securityDir : Path.of(".")).resolve(".vault.key");
            String envMaster = System.getenv("JARVIS_MASTER_KEY");
            byte[] saltBytes;
            char[] passwordChars;

            if (Files.exists(keyMaterialFile)) {
                String stored = Files.readString(keyMaterialFile, StandardCharsets.UTF_8).trim();
                String[] parts = stored.split(":", 2);
                saltBytes = Base64.getDecoder().decode(parts[0]);
                passwordChars = (envMaster != null && !envMaster.isBlank() ? envMaster : parts[1]).toCharArray();
            } else {
                saltBytes = new byte[16];
                byte[] randomPass = new byte[32];
                secureRandom.nextBytes(saltBytes);
                secureRandom.nextBytes(randomPass);
                String generatedSecret = Base64.getEncoder().encodeToString(randomPass);
                Files.writeString(
                        keyMaterialFile,
                        Base64.getEncoder().encodeToString(saltBytes) + ":" + generatedSecret,
                        StandardCharsets.UTF_8
                );
                restrictPermissions(keyMaterialFile);
                passwordChars = (envMaster != null && !envMaster.isBlank() ? envMaster : generatedSecret).toCharArray();
            }

            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            KeySpec spec = new PBEKeySpec(passwordChars, saltBytes, PBKDF2_ITERATIONS, 256);
            byte[] keyBytes = factory.generateSecret(spec).getEncoded();
            return new SecretKeySpec(keyBytes, "AES");
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize SecretManager key derivation", e);
        }
    }

    private void loadVault() {
        if (!Files.exists(vaultPath)) {
            return;
        }
        try {
            String json = Files.readString(vaultPath, StandardCharsets.UTF_8);
            Map<String, Object> raw = JsonUtil.toMap(json);
            raw.forEach((k, v) -> {
                if (v != null) {
                    encryptedEntries.put(k, String.valueOf(v));
                }
            });
        } catch (IOException e) {
            log.warn("Could not read encrypted vault file {}: {}", vaultPath, e.getMessage());
        }
    }

    private void persistVault() {
        try {
            if (vaultPath.getParent() != null) {
                Files.createDirectories(vaultPath.getParent());
            }
            Map<String, String> snapshot = new HashMap<>(encryptedEntries);
            Files.writeString(vaultPath, JsonUtil.toJson(snapshot), StandardCharsets.UTF_8);
            restrictPermissions(vaultPath);
        } catch (IOException e) {
            log.error("Could not persist encrypted vault file {}: {}", vaultPath, e.getMessage());
        }
    }

    private void restrictPermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE
            ));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystems (Windows NTFS) inherit user profile ACLs
        }
    }
}
