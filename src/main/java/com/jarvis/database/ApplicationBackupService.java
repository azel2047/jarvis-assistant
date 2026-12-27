package com.jarvis.database;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jarvis.util.JsonUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

public final class ApplicationBackupService {
    private static final long MAX_BYTES = 32L * 1024 * 1024;
    private static final int MAX_ROWS = 100_000;
    private static final ObjectMapper JSON = JsonUtil.mapper().copy()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> PREFERENCES = Set.of("ui.theme");
    private static final Pattern SECRET_FIELD = Pattern.compile("(?i).*(password|passwd|secret|token|api.?key|authorization|credential).*");
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)(?:bearer\\s+|(?:api[_-]?key|password|passwd|secret|token)\\s*[:=]\\s*)[^\\s,;\\\"}]+|\\bsk-[A-Za-z0-9_-]{12,}");
    private static final Pattern URL_AUTH = Pattern.compile("(?i)(https?://)[^/\\s:@]+:[^@\\s]+@");

    private record Table(String name, String columns, String parent, String foreignKey) {
        List<String> fields() { return List.of(columns.split(",")); }
    }

    // ponytail: explicit schema whitelist; extend only with a new reviewed archive version.
    private static final List<Table> TABLES = List.of(
            new Table("conversations", "title,ai_mode,provider_name,model_name,summary,is_pinned,is_archived,created_at,updated_at", null, null),
            new Table("messages", "conversation_id,role,content,provider_used,model_used,tool_name,tool_status,latency_ms,created_at,updated_at", "conversations", "conversation_id"),
            new Table("memories", "category,memory_key,content,importance,source,expires_at,created_at,updated_at", null, null),
            new Table("projects", "name,root_path,ide_command,description,tech_stack,status,created_at,updated_at", null, null),
            new Table("tasks", "project_id,title,description,priority,status,due_at,created_at,updated_at", "projects", "project_id"),
            new Table("reminders", "title,notes,remind_at,is_triggered,is_dismissed,recurrence,created_at,updated_at", null, null),
            new Table("automation_workflows", "name,description,trigger_phrase,schedule_cron,is_enabled,requires_approval,created_at,updated_at", null, null),
            new Table("workflow_steps", "workflow_id,step_order,step_name,action_type,parameters_json,condition_expr,max_retries,retry_delay_ms,requires_approval,risk_level,created_at,updated_at", "automation_workflows", "workflow_id"),
            new Table("user_preferences", "pref_key,pref_value,category", null, null),
            new Table("voice_settings", "wake_phrase,wake_sensitivity,stt_language,max_record_seconds,tts_engine,tts_voice,tts_speed,tts_volume", null, null),
            new Table("device_settings", "microphone_device_name,speaker_device_name,minimize_to_tray,quick_command_shortcut", null, null)
    );
    private static final Set<String> BOOLEAN_FIELDS = Set.of("is_pinned", "is_archived", "is_triggered", "is_dismissed", "is_enabled", "requires_approval", "minimize_to_tray");
    private static final Set<String> INTEGER_FIELDS = Set.of("conversation_id", "project_id", "workflow_id", "latency_ms", "importance", "step_order", "max_retries", "retry_delay_ms", "max_record_seconds");
    private static final Set<String> DECIMAL_FIELDS = Set.of("wake_sensitivity", "tts_speed", "tts_volume");
    private static final Set<String> NULLABLE_FIELDS = Set.of("provider_name", "model_name", "summary", "provider_used", "model_used", "tool_name", "tool_status", "expires_at", "ide_command", "description", "tech_stack", "project_id", "due_at", "notes", "trigger_phrase", "schedule_cron");

    private final DatabaseConnectionPool pool;
    private final long userId;

    public ApplicationBackupService(DatabaseConnectionPool pool, long activeUserId) {
        this.pool = java.util.Objects.requireNonNull(pool, "Database pool required");
        if (activeUserId <= 0) throw new IllegalArgumentException("Active user required");
        this.userId = activeUserId;
    }

    public void exportBackup(Path target) throws SQLException, IOException {
        exportBackup(target, UnaryOperator.identity());
    }

    public void exportBackup(Path target, UnaryOperator<String> redact) throws SQLException, IOException {
        ObjectNode archive = JSON.createObjectNode();
        archive.put("format", "jarvis-application-backup");
        archive.put("version", 1);
        archive.put("exportedAt", OffsetDateTime.now().toString());
        ObjectNode data = archive.putObject("tables");
        try (Connection connection = pool.getConnection()) {
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            try {
                for (Table table : TABLES) {
                    ArrayNode rows = data.putArray(table.name());
                    String filter = "user_id = ?";
                    if (table.name().equals("messages") || table.name().equals("workflow_steps")) {
                        filter = table.foreignKey() + " IN (SELECT id FROM " + table.parent() + " WHERE user_id = ?)";
                    }
                    try (PreparedStatement statement = connection.prepareStatement("SELECT id," + table.columns()
                            + " FROM " + table.name() + " WHERE " + filter + " ORDER BY id")) {
                        statement.setLong(1, userId);
                        try (ResultSet result = statement.executeQuery()) {
                            while (result.next()) {
                                if (table.name().equals("user_preferences") && !PREFERENCES.contains(result.getString("pref_key"))) continue;
                                ObjectNode row = rows.addObject();
                                row.put("id", result.getLong("id"));
                                for (String field : table.fields()) {
                                    Object value = result.getObject(field);
                                    if (value == null) row.putNull(field);
                                    else if (field.endsWith("_at")) row.put(field, result.getObject(field, OffsetDateTime.class).toString());
                                    else if (value instanceof String text) row.put(field, sanitize(text, redact));
                                    else row.set(field, JSON.valueToTree(value));
                                }
                                if (rows.size() > MAX_ROWS) throw new IOException("Backup exceeds row limit");
                            }
                        }
                    }
                }
                connection.commit();
            } catch (SQLException | IOException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
        }
        validate(archive);
        byte[] bytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(archive);
        if (bytes.length > MAX_BYTES) throw new IOException("Backup exceeds 32 MiB limit");
        Path absolute = target.toAbsolutePath();
        Files.createDirectories(absolute.getParent());
        Path temporary = Files.createTempFile(absolute.getParent(), ".jarvis-backup-", ".tmp");
        try {
            if (Files.getFileStore(temporary).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"));
            }
            Files.write(temporary, bytes);
            // Fail rather than truncate an existing archive on filesystems without atomic rename.
            Files.move(temporary, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public record RestoreResult(int insertedRows, int skippedSettings) { }

    public RestoreResult importBackup(Path source) throws IOException, SQLException {
        if (!Files.isRegularFile(source) || Files.size(source) > MAX_BYTES) {
            throw new IOException("Backup must be a regular JSON file, maximum 32 MiB");
        }
        byte[] bytes;
        try (var input = Files.newInputStream(source)) {
            bytes = input.readNBytes((int) MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) throw new IOException("Backup exceeds 32 MiB limit");
        JsonNode archive = JSON.readTree(bytes);
        validate(archive);
        String suffix = " [restore " + UUID.randomUUID() + "]";
        Map<String, Map<Long, Long>> ids = new HashMap<>();
        int inserted = 0;
        int skipped = 0;
        try (Connection connection = pool.getConnection()) {
            connection.setAutoCommit(false);
            try {
                for (Table table : TABLES) {
                    Map<Long, Long> mapping = new HashMap<>();
                    ids.put(table.name(), mapping);
                    for (JsonNode raw : archive.path("tables").path(table.name())) {
                        ObjectNode row = ((ObjectNode) raw).deepCopy();
                        if (table.name().equals("projects") || table.name().equals("automation_workflows")) {
                            int limit = table.name().equals("projects") ? 150 : 160;
                            row.put("name", copyName(row.path("name").asText(), suffix, limit));
                        }
                        if (table.name().equals("memories")) {
                            row.put("memory_key", copyName(row.path("memory_key").asText(), suffix, 192));
                        }
                        // Imported content must not start timers or actions before local review.
                        if (table.name().equals("automation_workflows")) {
                            row.put("is_enabled", false);
                            row.put("requires_approval", true);
                        }
                        if (table.name().equals("workflow_steps")) row.put("requires_approval", true);
                        if (table.name().equals("reminders")) {
                            row.put("is_triggered", true);
                            row.put("is_dismissed", true);
                        }
                        if (table.foreignKey() != null && !row.path(table.foreignKey()).isNull()) {
                            row.put(table.foreignKey(), ids.get(table.parent()).get(row.path(table.foreignKey()).longValue()));
                        }
                        boolean owned = !table.name().equals("messages") && !table.name().equals("workflow_steps");
                        String columns = (owned ? "user_id," : "") + table.columns();
                        String placeholders = String.join(",", java.util.Collections.nCopies(columns.split(",").length, "?"));
                        String conflict = switch (table.name()) {
                            case "user_preferences" -> " ON CONFLICT (user_id,pref_key) DO NOTHING";
                            case "voice_settings", "device_settings" -> " ON CONFLICT (user_id) DO NOTHING";
                            default -> "";
                        };
                        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO " + table.name()
                                + " (" + columns + ") VALUES (" + placeholders + ")" + conflict + " RETURNING id")) {
                            int index = 1;
                            if (owned) statement.setLong(index++, userId);
                            for (String field : table.fields()) bind(statement, index++, field, row.get(field));
                            try (ResultSet result = statement.executeQuery()) {
                                if (result.next()) {
                                    mapping.put(raw.path("id").longValue(), result.getLong(1));
                                    inserted++;
                                } else skipped++;
                            }
                        }
                    }
                }
                connection.commit();
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
        }
        return new RestoreResult(inserted, skipped);
    }

    public static void validate(JsonNode archive) throws IOException {
        if (archive == null || !archive.isObject() || !archive.path("format").asText().equals("jarvis-application-backup")) {
            throw new IOException("Unsupported backup. Legacy memory-only files are not imported; keep the original file.");
        }
        if (!archive.path("version").isIntegralNumber() || archive.path("version").intValue() != 1) {
            throw new IOException("Unsupported backup version");
        }
        requireFields(archive, Set.of("format", "version", "exportedAt", "tables"));
        timestamp(archive.path("exportedAt"));
        JsonNode data = archive.path("tables");
        Set<String> tableNames = new HashSet<>();
        TABLES.forEach(table -> tableNames.add(table.name()));
        requireFields(data, tableNames);
        Map<String, Set<Long>> ids = new LinkedHashMap<>();
        int count = 0;
        for (Table table : TABLES) {
            JsonNode rows = data.path(table.name());
            if (!rows.isArray()) throw new IOException("Expected rows for " + table.name());
            Set<Long> tableIds = new HashSet<>();
            Set<String> uniqueKeys = new HashSet<>();
            ids.put(table.name(), tableIds);
            Set<String> fields = new HashSet<>(table.fields());
            fields.add("id");
            for (JsonNode row : rows) {
                if (++count > MAX_ROWS) throw new IOException("Backup exceeds row limit");
                requireFields(row, fields);
                JsonNode id = row.path("id");
                if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0 || !tableIds.add(id.longValue())) {
                    throw new IOException("Invalid or duplicate ID in " + table.name());
                }
                for (String field : table.fields()) validateValue(field, row.get(field));
                if (table.foreignKey() != null && !row.path(table.foreignKey()).isNull()
                        && !ids.get(table.parent()).contains(row.path(table.foreignKey()).longValue())) {
                    throw new IOException("Missing parent for " + table.name());
                }
                if (table.name().equals("user_preferences") && !PREFERENCES.contains(row.path("pref_key").asText())) {
                    throw new IOException("Preference not allowed in backup");
                }
                String unique = switch (table.name()) {
                    case "memories" -> row.path("category").asText() + "\u0000" + row.path("memory_key").asText();
                    case "projects", "automation_workflows" -> row.path("name").asText();
                    case "workflow_steps" -> row.path("workflow_id").asText() + ":" + row.path("step_order").asText();
                    case "user_preferences" -> row.path("pref_key").asText();
                    case "voice_settings", "device_settings" -> "singleton";
                    default -> null;
                };
                if (unique != null && !uniqueKeys.add(unique)) throw new IOException("Duplicate record in " + table.name());
                if (table.name().equals("workflow_steps")) {
                    JsonNode parameters = JSON.readTree(row.path("parameters_json").asText());
                    if (parameters == null || !parameters.isObject()) throw new IOException("Workflow parameters must be a JSON object");
                }
            }
        }
    }

    private static void requireFields(JsonNode object, Set<String> allowed) throws IOException {
        if (!object.isObject() || object.size() != allowed.size()) throw new IOException("Invalid backup fields");
        var fields = object.fieldNames();
        while (fields.hasNext()) if (!allowed.contains(fields.next())) throw new IOException("Unknown backup field");
    }

    private static void validateValue(String field, JsonNode value) throws IOException {
        if (value.isNull()) {
            if (!NULLABLE_FIELDS.contains(field)) throw new IOException("Missing value for " + field);
            return;
        }
        boolean valid;
        if (BOOLEAN_FIELDS.contains(field)) valid = value.isBoolean();
        else if (INTEGER_FIELDS.contains(field)) valid = value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0;
        else if (DECIMAL_FIELDS.contains(field)) valid = value.isNumber() && Double.isFinite(value.doubleValue());
        else valid = value.isTextual() && value.textValue().length() <= 1_000_000 && !value.textValue().contains("\u0000");
        if (!valid) throw new IOException("Invalid value for " + field);
        if (field.endsWith("_at")) timestamp(value);
    }

    private static void timestamp(JsonNode value) throws IOException {
        try { OffsetDateTime.parse(value.asText()); }
        catch (RuntimeException exception) { throw new IOException("Invalid timestamp", exception); }
    }

    private static String copyName(String original, String suffix, int limit) {
        // Include the original row key separately to avoid collisions after truncating long names.
        String uniqueSuffix = suffix + "-" + UUID.randomUUID().toString().substring(0, 8);
        return original.substring(0, Math.min(original.length(), limit - uniqueSuffix.length())) + uniqueSuffix;
    }

    private static void bind(PreparedStatement statement, int index, String field, JsonNode value) throws SQLException {
        if (value.isNull()) statement.setNull(index, Types.NULL);
        else if (field.endsWith("_at")) statement.setObject(index, OffsetDateTime.parse(value.asText()));
        else if (value.isBoolean()) statement.setBoolean(index, value.booleanValue());
        else if (value.isIntegralNumber()) statement.setLong(index, value.longValue());
        else if (value.isNumber()) statement.setDouble(index, value.doubleValue());
        else statement.setString(index, value.asText());
    }

    private static String sanitize(String text, UnaryOperator<String> redact) {
        try {
            JsonNode node = JSON.readTree(text);
            if (node != null && (node.isObject() || node.isArray())) {
                sanitizeJson(node, redact);
                return JSON.writeValueAsString(node);
            }
        } catch (IOException ignored) { }
        return sanitizeText(text, redact);
    }

    private static void sanitizeJson(JsonNode node, UnaryOperator<String> redact) {
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            var fields = object.fieldNames();
            while (fields.hasNext()) {
                String key = fields.next();
                JsonNode value = object.get(key);
                if (SECRET_FIELD.matcher(key).matches()) object.put(key, "[REDACTED]");
                else if (value.isTextual()) object.put(key, sanitizeText(value.asText(), redact));
                else sanitizeJson(value, redact);
            }
        } else if (node.isArray()) {
            ArrayNode array = (ArrayNode) node;
            for (int i = 0; i < array.size(); i++) {
                if (array.get(i).isTextual()) array.set(i, JSON.getNodeFactory().textNode(sanitizeText(array.get(i).asText(), redact)));
                else sanitizeJson(array.get(i), redact);
            }
        }
    }

    private static String sanitizeText(String text, UnaryOperator<String> redact) {
        return CREDENTIAL.matcher(URL_AUTH.matcher(redact.apply(text)).replaceAll("$1[REDACTED]@")).replaceAll("[REDACTED]");
    }
}
