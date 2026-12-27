package com.jarvis.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.core.TaskCancellation;
import java.util.concurrent.CancellationException;
import com.jarvis.security.PermissionManager;
import com.jarvis.security.PermissionManager.AuthorizationDecision;
import com.jarvis.util.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses structured tool calls from AI responses, enforces PermissionManager authorization,
 * executes the verified tool handler, and returns structured execution outcomes.
 */
public class ToolCallingEngine {

    private static final Logger log = LoggerFactory.getLogger(ToolCallingEngine.class);

    private static final Pattern TOOL_CALL_BLOCK = Pattern.compile(
            "```(?:tool_call|json)?\\s*(\\{.*?\\})\\s*```",
            Pattern.DOTALL
    );

    /**
     * permissionKey null means the handler performs its own authorization (for tools whose approval
     * summary must stay safe, e.g. DesktopSessionService.perform, and must not prompt twice).
     */
    public record ToolDefinition(
            String name,
            String permissionKey,
            String description,
            String parameterSchemaHint,
            Function<Map<String, Object>, ToolExecutionResult> handler
    ) {
    }

    public record ToolCallRequest(String toolName, Map<String, Object> arguments, String rawJson) {
    }

    public record ToolExecutionResult(boolean success, String toolName, String status, String output) {
    }

    private final PermissionManager permissionManager;
    private final Map<String, ToolDefinition> tools = new LinkedHashMap<>();

    public ToolCallingEngine(PermissionManager permissionManager) {
        this.permissionManager = permissionManager;
    }

    public void registerTool(ToolDefinition definition) {
        tools.put(definition.name(), definition);
    }

    public String describeRegisteredTools() {
        StringBuilder sb = new StringBuilder();
        for (ToolDefinition def : tools.values()) {
            sb.append("- ").append(def.name())
                    .append(": ").append(def.description())
                    .append(" | Args: ").append(def.parameterSchemaHint())
                    .append("\n");
        }
        return sb.toString();
    }

    public List<ToolCallRequest> extractToolCalls(String llmOutput) {
        List<ToolCallRequest> requests = new ArrayList<>();
        if (llmOutput == null || llmOutput.isBlank()) {
            return requests;
        }
        Matcher matcher = TOOL_CALL_BLOCK.matcher(llmOutput);
        while (matcher.find()) {
            addIfToolCall(matcher.group(1).trim(), requests);
        }
        // Small local models often emit a bare tool JSON object without the fenced block.
        if (requests.isEmpty()) {
            int start = llmOutput.indexOf('{');
            while (start >= 0 && requests.isEmpty()) {
                int end = matchingBrace(llmOutput, start);
                if (end < 0) {
                    break;
                }
                addIfToolCall(llmOutput.substring(start, end + 1), requests);
                start = llmOutput.indexOf('{', start + 1);
            }
        }
        return requests;
    }

    private int matchingBrace(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private void addIfToolCall(String json, List<ToolCallRequest> requests) {
        try {
            JsonNode node = JsonUtil.readTree(json);
            if (!node.isObject()) {
                return;
            }
            String name = node.path("tool").asText("");
            if (name.isBlank()) {
                return;
            }
            String argsJson = node.has("arguments") ? node.get("arguments").toString() : "{}";
            requests.add(new ToolCallRequest(name, JsonUtil.toMap(argsJson), json));
        } catch (Exception e) {
            log.warn("Malformed tool_call JSON ignored: {}", e.getMessage());
        }
    }

    public ToolExecutionResult executeToolCall(ToolCallRequest request, String actor) {
        TaskCancellation.check();
        ToolDefinition def = tools.get(request.toolName());
        if (def == null) {
            // Still log unauthorized/unknown tool attempt through PermissionManager
            permissionManager.authorize(request.toolName(), "Attempted unknown tool invocation", request.rawJson(), actor);
            return new ToolExecutionResult(false, request.toolName(), "FAILED",
                    "Unknown tool '" + request.toolName() + "'. Only registered JARVIS tools may be invoked.");
        }

        if (def.permissionKey() != null) {
            String summary = def.description() + " (" + request.arguments() + ")";
            AuthorizationDecision decision = permissionManager.authorize(
                    def.permissionKey(),
                    summary,
                    JsonUtil.toJson(request.arguments()),
                    actor
            );

            TaskCancellation.check();
            if (!decision.permitted()) {
                return new ToolExecutionResult(false, def.name(), "REJECTED",
                        "Permission denied: " + decision.reason());
            }
        }

        try {
            TaskCancellation.check();
            ToolExecutionResult result = def.handler().apply(request.arguments());
            TaskCancellation.check();
            return result != null ? result : new ToolExecutionResult(false, def.name(), "FAILED", "Tool returned null result");
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            TaskCancellation.check();
            log.error("Tool execution failed for {}: {}", def.name(), e.getMessage(), e);
            return new ToolExecutionResult(false, def.name(), "FAILED", "Execution error: " + e.getMessage());
        }
    }

    public Optional<ToolDefinition> findTool(String name) {
        return Optional.ofNullable(tools.get(name));
    }
}
