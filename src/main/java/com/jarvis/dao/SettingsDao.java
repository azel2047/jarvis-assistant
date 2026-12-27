package com.jarvis.dao;

import com.jarvis.database.DatabaseConnectionPool;
import com.jarvis.model.ConfigModels.AIProviderConfig;
import com.jarvis.model.ConfigModels.DeviceSettings;
import com.jarvis.model.ConfigModels.RegisteredApp;
import com.jarvis.model.ConfigModels.VoiceSettings;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class SettingsDao extends BaseDao {

    public SettingsDao(DatabaseConnectionPool pool) {
        super(pool);
    }

    @Override
    public String tableName() {
        return "ai_provider_configs";
    }

    public RegisteredApp upsertApplication(long userId, String appName, String aliases, String execPath,
                                           String arguments, String osPlatform, boolean favorite) throws SQLException {
        String sql = """
                INSERT INTO application_registry (user_id, app_name, alias_keywords, executable_path, arguments, os_platform, is_favorite)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, app_name, os_platform)
                DO UPDATE SET alias_keywords = EXCLUDED.alias_keywords,
                              executable_path = EXCLUDED.executable_path,
                              arguments = EXCLUDED.arguments,
                              is_favorite = EXCLUDED.is_favorite
                RETURNING id, user_id, app_name, alias_keywords, executable_path, arguments, os_platform, is_favorite, created_at
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, appName);
            ps.setString(3, aliases);
            ps.setString(4, execPath);
            ps.setString(5, arguments);
            ps.setString(6, osPlatform == null ? "ALL" : osPlatform);
            ps.setBoolean(7, favorite);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapApp(rs);
            }
        }
    }

    public List<RegisteredApp> listApplications(long userId) throws SQLException {
        String sql = "SELECT id, user_id, app_name, alias_keywords, executable_path, arguments, os_platform, is_favorite, created_at FROM application_registry WHERE user_id = ? ORDER BY is_favorite DESC, app_name ASC";
        List<RegisteredApp> list = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapApp(rs));
                }
            }
        }
        return list;
    }

    public void deleteApplication(long appId) throws SQLException {
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM application_registry WHERE id = ?")) {
            ps.setLong(1, appId);
            ps.executeUpdate();
        }
    }

    public List<AIProviderConfig> listProviderConfigs() throws SQLException {
        String sql = "SELECT id, provider_id, display_name, provider_type, base_url, default_model, vision_model, embedding_model, secret_key_ref, is_enabled, timeout_seconds FROM ai_provider_configs ORDER BY id ASC";
        List<AIProviderConfig> list = new ArrayList<>();
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(mapProvider(rs));
            }
        }
        return list;
    }

    public Optional<AIProviderConfig> findProviderConfig(String providerId) throws SQLException {
        String sql = "SELECT id, provider_id, display_name, provider_type, base_url, default_model, vision_model, embedding_model, secret_key_ref, is_enabled, timeout_seconds FROM ai_provider_configs WHERE provider_id = ?";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, providerId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapProvider(rs)) : Optional.empty();
            }
        }
    }

    public AIProviderConfig upsertProviderConfig(String providerId, String displayName, String providerType,
                                                 String baseUrl, String defaultModel, String visionModel,
                                                 String embeddingModel, String secretKeyRef,
                                                 boolean enabled, int timeoutSeconds) throws SQLException {
        String sql = """
                INSERT INTO ai_provider_configs (provider_id, display_name, provider_type, base_url, default_model, vision_model, embedding_model, secret_key_ref, is_enabled, timeout_seconds)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (provider_id)
                DO UPDATE SET display_name = EXCLUDED.display_name,
                              provider_type = EXCLUDED.provider_type,
                              base_url = EXCLUDED.base_url,
                              default_model = EXCLUDED.default_model,
                              vision_model = EXCLUDED.vision_model,
                              embedding_model = EXCLUDED.embedding_model,
                              secret_key_ref = EXCLUDED.secret_key_ref,
                              is_enabled = EXCLUDED.is_enabled,
                              timeout_seconds = EXCLUDED.timeout_seconds
                RETURNING id, provider_id, display_name, provider_type, base_url, default_model, vision_model, embedding_model, secret_key_ref, is_enabled, timeout_seconds
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, providerId);
            ps.setString(2, displayName);
            ps.setString(3, providerType);
            ps.setString(4, baseUrl);
            ps.setString(5, defaultModel);
            ps.setString(6, visionModel);
            ps.setString(7, embeddingModel);
            ps.setString(8, secretKeyRef);
            ps.setBoolean(9, enabled);
            ps.setInt(10, Math.min(600, Math.max(5, timeoutSeconds)));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapProvider(rs);
            }
        }
    }

    public Optional<VoiceSettings> getVoiceSettings(long userId) throws SQLException {
        String sql = "SELECT id, user_id, wake_phrase, wake_sensitivity, always_listening, stt_language, max_record_seconds, tts_engine, tts_voice, tts_speed, tts_volume, retain_audio FROM voice_settings WHERE user_id = ?";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapVoice(rs)) : Optional.empty();
            }
        }
    }

    public VoiceSettings saveVoiceSettings(VoiceSettings vs) throws SQLException {
        String sql = """
                INSERT INTO voice_settings (user_id, wake_phrase, wake_sensitivity, always_listening, stt_language, max_record_seconds, tts_engine, tts_voice, tts_speed, tts_volume, retain_audio)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id)
                DO UPDATE SET wake_phrase = EXCLUDED.wake_phrase,
                              wake_sensitivity = EXCLUDED.wake_sensitivity,
                              always_listening = EXCLUDED.always_listening,
                              stt_language = EXCLUDED.stt_language,
                              max_record_seconds = EXCLUDED.max_record_seconds,
                              tts_engine = EXCLUDED.tts_engine,
                              tts_voice = EXCLUDED.tts_voice,
                              tts_speed = EXCLUDED.tts_speed,
                              tts_volume = EXCLUDED.tts_volume,
                              retain_audio = EXCLUDED.retain_audio
                RETURNING id, user_id, wake_phrase, wake_sensitivity, always_listening, stt_language, max_record_seconds, tts_engine, tts_voice, tts_speed, tts_volume, retain_audio
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, vs.userId());
            ps.setString(2, vs.wakePhrase());
            ps.setDouble(3, Math.min(0.99, Math.max(0.1, vs.wakeSensitivity())));
            ps.setBoolean(4, vs.alwaysListening());
            ps.setString(5, vs.sttLanguage());
            ps.setInt(6, Math.min(60, Math.max(2, vs.maxRecordSeconds())));
            ps.setString(7, vs.ttsEngine());
            ps.setString(8, vs.ttsVoice());
            ps.setDouble(9, Math.min(2.5, Math.max(0.5, vs.ttsSpeed())));
            ps.setDouble(10, Math.min(1.0, Math.max(0.0, vs.ttsVolume())));
            ps.setBoolean(11, vs.retainAudio());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapVoice(rs);
            }
        }
    }

    public Optional<DeviceSettings> getDeviceSettings(long userId) throws SQLException {
        String sql = "SELECT id, user_id, microphone_device_name, speaker_device_name, screen_capture_indicator, minimize_to_tray, launch_on_startup, quick_command_shortcut FROM device_settings WHERE user_id = ?";
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapDevice(rs)) : Optional.empty();
            }
        }
    }

    public DeviceSettings saveDeviceSettings(DeviceSettings ds) throws SQLException {
        String sql = """
                INSERT INTO device_settings (user_id, microphone_device_name, speaker_device_name, screen_capture_indicator, minimize_to_tray, launch_on_startup, quick_command_shortcut)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id)
                DO UPDATE SET microphone_device_name = EXCLUDED.microphone_device_name,
                              speaker_device_name = EXCLUDED.speaker_device_name,
                              screen_capture_indicator = EXCLUDED.screen_capture_indicator,
                              minimize_to_tray = EXCLUDED.minimize_to_tray,
                              launch_on_startup = EXCLUDED.launch_on_startup,
                              quick_command_shortcut = EXCLUDED.quick_command_shortcut
                RETURNING id, user_id, microphone_device_name, speaker_device_name, screen_capture_indicator, minimize_to_tray, launch_on_startup, quick_command_shortcut
                """;
        try (Connection conn = pool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, ds.userId());
            ps.setString(2, ds.microphoneDeviceName());
            ps.setString(3, ds.speakerDeviceName());
            ps.setBoolean(4, ds.screenCaptureIndicator());
            ps.setBoolean(5, ds.minimizeToTray());
            ps.setBoolean(6, ds.launchOnStartup());
            ps.setString(7, ds.quickCommandShortcut());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapDevice(rs);
            }
        }
    }

    private RegisteredApp mapApp(ResultSet rs) throws SQLException {
        return new RegisteredApp(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("app_name"),
                rs.getString("alias_keywords"),
                rs.getString("executable_path"),
                rs.getString("arguments"),
                rs.getString("os_platform"),
                rs.getBoolean("is_favorite"),
                rs.getObject("created_at", OffsetDateTime.class)
        );
    }

    private AIProviderConfig mapProvider(ResultSet rs) throws SQLException {
        return new AIProviderConfig(
                rs.getLong("id"),
                rs.getString("provider_id"),
                rs.getString("display_name"),
                rs.getString("provider_type"),
                rs.getString("base_url"),
                rs.getString("default_model"),
                rs.getString("vision_model"),
                rs.getString("embedding_model"),
                rs.getString("secret_key_ref"),
                rs.getBoolean("is_enabled"),
                rs.getInt("timeout_seconds")
        );
    }

    private VoiceSettings mapVoice(ResultSet rs) throws SQLException {
        return new VoiceSettings(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("wake_phrase"),
                rs.getDouble("wake_sensitivity"),
                rs.getBoolean("always_listening"),
                rs.getString("stt_language"),
                rs.getInt("max_record_seconds"),
                rs.getString("tts_engine"),
                rs.getString("tts_voice"),
                rs.getDouble("tts_speed"),
                rs.getDouble("tts_volume"),
                rs.getBoolean("retain_audio")
        );
    }

    private DeviceSettings mapDevice(ResultSet rs) throws SQLException {
        return new DeviceSettings(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("microphone_device_name"),
                rs.getString("speaker_device_name"),
                rs.getBoolean("screen_capture_indicator"),
                rs.getBoolean("minimize_to_tray"),
                rs.getBoolean("launch_on_startup"),
                rs.getString("quick_command_shortcut")
        );
    }
}
