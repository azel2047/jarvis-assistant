package com.jarvis.ai;

import com.fasterxml.jackson.databind.JsonNode;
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
            "```tool_call\\s*(\\{.*?\\})\\s*```",
            Pattern.DOTALL
    );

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
            String json = matcher.group(1).trim();
            try {
                JsonNode node = JsonUtil.readTree(json);
                String name = node.path("tool").asText("");
                if (!name.isBlank()) {
                    String argsJson = node.has("arguments") ? node.get("arguments").toString() : "{}";
                    requests.add(new ToolCallRequest(name, JsonUtil.toMap(argsJson), json));
                }
            } catch (Exception e) {
                log.warn("Malformed tool_call JSON ignored: {}", e.getMessage());
            }
        }
        return requests;
    }

    public ToolExecutionResult executeToolCall(ToolCallRequest request, String actor) {
        ToolDefinition def = tools.get(request.toolName());
        if (def == null) {
            // Still log unauthorized/unknown tool attempt through PermissionManager
            permissionManager.authorize(request.toolName(), "Attempted unknown tool invocation", request.rawJson(), actor);
            return new ToolExecutionResult(false, request.toolName(), "FAILED",
                    "Unknown tool '" + request.toolName() + "'. Only registered JARVIS tools may be invoked.");
        }

        String summary = def.description() + " (" + request.arguments() + ")";
        AuthorizationDecision decision = permissionManager.authorize(
                def.permissionKey(),
                summary,
                JsonUtil.toJson(request.arguments()),
                actor
        );

        if (!decision.permitted()) {
            return new ToolExecutionResult(false, def.name(), "REJECTED",
                    "Permission denied: " + decision.reason());
        }

        try {
            ToolExecutionResult result = def.handler().apply(request.arguments());
            return result != null ? result : new ToolExecutionResult(false, def.name(), "FAILED", "Tool returned null result");
        } catch (Exception e) {
            log.error("Tool execution failed for {}: {}", def.name(), e.getMessage(), e);
            return new ToolExecutionResult(false, def.name(), "FAILED", "Execution error: " + e.getMessage());
        }
    }

    public Optional<ToolDefinition> findTool(String name) {
        return Optional.ofNullable(tools.get(name));
    }
}
