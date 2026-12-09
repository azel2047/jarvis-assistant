package com.jarvis.config;

import com.jarvis.security.SecretManager;
import com.jarvis.util.OSDetector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Loads configuration from bundled defaults, user configuration file (~/.jarvis/config/jarvis.properties),
 * optional .env file, and OS environment variables while strictly preventing plaintext credential storage.
 */
public class SecureConfigurationService {

    private static final Logger log = LoggerFactory.getLogger(SecureConfigurationService.class);

    private final Properties properties = new Properties();
    private final Path userConfigPath;
    private final SecretManager secretManager;

    public SecureConfigurationService(SecretManager secretManager) {
        this(secretManager, Path.of(System.getProperty("user.home", "."), ".jarvis", "config", "jarvis.properties"));
    }

    public SecureConfigurationService(SecretManager secretManager, Path userConfigPath) {
        this.secretManager = secretManager;
        this.userConfigPath = userConfigPath;
        loadDefaults();
        loadDotEnvIfPresent(Path.of(".env"));
        loadUserOverrides();
    }

    private void loadDefaults() {
        try (InputStream in = getClass().getResourceAsStream("/config/jarvis-defaults.properties")) {
            if (in != null) {
                properties.load(in);
            }
        } catch (IOException e) {
            log.warn("Failed to load bundled default properties: {}", e.getMessage());
        }
    }

    private void loadDotEnvIfPresent(Path dotEnvPath) {
        if (!Files.exists(dotEnvPath)) {
            return;
        }
        try {
            List<String> lines = Files.readAllLines(dotEnvPath, StandardCharsets.UTF_8);
            for (String rawLine : lines) {
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith("#") || !line.contains("=")) {
                    continue;
                }
                int idx = line.indexOf('=');
                String key = line.substring(0, idx).trim();
                String val = line.substring(idx + 1).trim();
                if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
                    val = val.substring(1, val.length() - 1);
                }
                if (isSensitiveKeyName(key)) {
                    secretManager.storeSecret(key, val);
                } else {
                    properties.setProperty(envKeyToPropertyKey(key), val);
                }
            }
        } catch (IOException e) {
            log.warn("Could not read .env file: {}", e.getMessage());
        }
    }

    private void loadUserOverrides() {
        if (!Files.exists(userConfigPath)) {
            return;
        }
        try (InputStream in = Files.newInputStream(userConfigPath)) {
            Properties userProps = new Properties();
            userProps.load(in);
            userProps.forEach((k, v) -> {
                String keyStr = String.valueOf(k);
                String valStr = String.valueOf(v);
                if (isSensitiveKeyName(keyStr)) {
                    log.warn("Migrated plaintext secret key '{}' out of properties into SecretManager", keyStr);
                    secretManager.storeSecret(propertyKeyToEnvKey(keyStr), valStr);
                } else {
                    properties.setProperty(keyStr, valStr);
                }
            });
        } catch (IOException e) {
            log.warn("Failed to load user config from {}: {}", userConfigPath, e.getMessage());
        }
    }

    public String getString(String key, String defaultValue) {
        String envName = propertyKeyToEnvKey(key);
        String envValue = System.getenv(envName);
        if (envValue != null && !envValue.isBlank()) {
            return OSDetector.expandUserPath(envValue.trim());
        }
        String sysProp = System.getProperty(key);
        if (sysProp != null && !sysProp.isBlank()) {
            return OSDetector.expandUserPath(sysProp.trim());
        }
        String val = properties.getProperty(key, defaultValue);
        return val != null ? OSDetector.expandUserPath(val) : defaultValue;
    }

    public String getString(String key) {
        return getString(key, "");
    }

    public int getInt(String key, int defaultValue) {
        String raw = getString(key, String.valueOf(defaultValue));
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public double getDouble(String key, double defaultValue) {
        String raw = getString(key, String.valueOf(defaultValue));
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        String raw = getString(key, String.valueOf(defaultValue));
        return Boolean.parseBoolean(raw.trim());
    }

    public void setProperty(String key, String value) {
        if (key == null || key.isBlank()) {
            return;
        }
        if (isSensitiveKeyName(key)) {
            throw new SecurityException("Credentials and API keys must be stored via SecretManager, never in properties");
        }
        properties.setProperty(key, value == null ? "" : value);
    }

    public void saveUserConfig() {
        try {
            if (userConfigPath.getParent() != null) {
                Files.createDirectories(userConfigPath.getParent());
            }
            Properties safeCopy = new Properties();
            properties.forEach((k, v) -> {
                String keyStr = String.valueOf(k);
                if (!isSensitiveKeyName(keyStr)) {
                    safeCopy.setProperty(keyStr, String.valueOf(v));
                }
            });
            try (OutputStream out = Files.newOutputStream(userConfigPath)) {
                safeCopy.store(out, "J.A.R.V.I.S User Configuration (Non-Secret Settings Only)");
            }
        } catch (IOException e) {
            log.error("Failed to save user configuration: {}", e.getMessage());
        }
    }

    public static boolean isSensitiveKeyName(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        if (lower.endsWith("secret_key_ref") || lower.endsWith("secretkeyref")) {
            return false;
        }
        return lower.contains("apikey")
                || lower.contains("api_key")
                || lower.contains("secret")
                || lower.contains("password")
                || lower.contains("bearer")
                || lower.endsWith(".token")
                || lower.endsWith("_token");
    }

    public SecretManager secretManager() {
        return secretManager;
    }

    public Path userConfigPath() {
        return userConfigPath;
    }

    private String propertyKeyToEnvKey(String propKey) {
        return propKey.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
    }

    private String envKeyToPropertyKey(String envKey) {
        if (envKey.startsWith("JARVIS_DB_")) {
            return "jarvis.db." + envKey.substring("JARVIS_DB_".length()).toLowerCase(Locale.ROOT);
        }
        return envKey.toLowerCase(Locale.ROOT).replace('_', '.');
    }
}
