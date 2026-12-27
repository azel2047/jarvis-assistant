package com.jarvis.ai;

import com.jarvis.ai.ToolCallingEngine.ToolCallRequest;
import com.jarvis.ai.ToolCallingEngine.ToolDefinition;
import com.jarvis.ai.ToolCallingEngine.ToolExecutionResult;
import com.jarvis.security.ActionApprovalService;
import com.jarvis.security.AuditLogService;
import com.jarvis.security.PermissionManager;
import com.jarvis.security.PromptInjectionGuard;
import com.jarvis.security.SecretManager;
import com.jarvis.security.ToolPermissionRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ToolCallingEngineTest {

    @TempDir
    Path tempDir;

    /** Null permission key means the handler owns authorization, so no second prompt appears. */
    @Test
    void nullPermissionKeySkipsEngineAuthorizationOnce() {
        SecretManager secrets = new SecretManager(tempDir.resolve("vault.json"));
        AuditLogService audit = new AuditLogService(null, secrets);
        ToolPermissionRegistry registry = new ToolPermissionRegistry(null);
        PermissionManager permissions = new PermissionManager(registry,
                new ActionApprovalService(null, secrets, audit), audit, new PromptInjectionGuard());
        AtomicInteger approvals = new AtomicInteger();
        permissions.approvalService().setInteractiveApprovalHandler(approval -> {
            approvals.incrementAndGet();
            return java.util.concurrent.CompletableFuture.completedFuture(true);
        });

        ToolCallingEngine engine = new ToolCallingEngine(permissions);
        AtomicInteger handlerRuns = new AtomicInteger();
        engine.registerTool(new ToolDefinition("desktop_input", null, "Self-authorized action", "{}",
                args -> {
                    handlerRuns.incrementAndGet();
                    return new ToolExecutionResult(true, "desktop_input", "SUCCESS", "OK: handled");
                }));

        ToolExecutionResult result = engine.executeToolCall(
                new ToolCallRequest("desktop_input", Map.of("action", "click"), "{}"), "TEST");

        assertTrue(result.success());
        assertEquals(1, handlerRuns.get());
        assertEquals(0, approvals.get(), "engine must not add a second approval dialog");
    }

    @Test
    void parsesBareToolJsonWithoutFence() {
        SecretManager secrets = new SecretManager(tempDir.resolve("vault.json"));
        AuditLogService audit = new AuditLogService(null, secrets);
        ToolCallingEngine engine = new ToolCallingEngine(new PermissionManager(new ToolPermissionRegistry(null),
                new ActionApprovalService(null, secrets, audit), audit, new PromptInjectionGuard()));

        var bare = engine.extractToolCalls("{\"tool\": \"desktop_input\", \"arguments\": {\"action\": \"click\", \"x\": 100}}");
        assertEquals(1, bare.size());
        assertEquals("desktop_input", bare.get(0).toolName());
        assertEquals("click", bare.get(0).arguments().get("action"));

        var fencedJson = engine.extractToolCalls("```json\n{\"tool\": \"open_application\", \"arguments\": {\"app\": \"spotify\"}}\n```");
        assertEquals(1, fencedJson.size());
        assertEquals("open_application", fencedJson.get(0).toolName());

        assertTrue(engine.extractToolCalls("{\"answer\": 42}").isEmpty());
        assertTrue(engine.extractToolCalls("Hello there").isEmpty());
    }

    @Test
    void registeredPermissionStillGatesHandler() {
        SecretManager secrets = new SecretManager(tempDir.resolve("vault.json"));
        AuditLogService audit = new AuditLogService(null, secrets);
        PermissionManager permissions = new PermissionManager(new ToolPermissionRegistry(null),
                new ActionApprovalService(null, secrets, audit), audit, new PromptInjectionGuard());
        permissions.approvalService().setInteractiveApprovalHandler(approval ->
                java.util.concurrent.CompletableFuture.completedFuture(false));

        ToolCallingEngine engine = new ToolCallingEngine(permissions);
        AtomicInteger handlerRuns = new AtomicInteger();
        engine.registerTool(new ToolDefinition("delete_file", "delete_file", "Delete", "{}",
                args -> {
                    handlerRuns.incrementAndGet();
                    return new ToolExecutionResult(true, "delete_file", "SUCCESS", "deleted");
                }));

        ToolExecutionResult result = engine.executeToolCall(
                new ToolCallRequest("delete_file", Map.of("path", "/tmp/x"), "{}"), "TEST");

        assertFalse(result.success());
        assertEquals("REJECTED", result.status());
        assertEquals(0, handlerRuns.get());
    }
}
