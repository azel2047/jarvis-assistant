package com.jarvis.security;

import com.jarvis.ai.ToolCallingEngine;
import com.jarvis.core.TaskCancellation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ApprovalCancellationTest {
    @TempDir Path tempDir;

    @Test
    void interruptedApprovalIsDeniedAndLateUiApprovalCannotRestoreIt() throws Exception {
        SecretManager secrets = new SecretManager(tempDir.resolve("vault.json"));
        ActionApprovalService service = new ActionApprovalService(null, secrets, new AuditLogService(null, secrets));
        CompletableFuture<Boolean> ui = new CompletableFuture<>();
        CountDownLatch waiting = new CountDownLatch(1);
        service.setInteractiveApprovalHandler(approval -> {
            waiting.countDown();
            return ui;
        });
        CompletableFuture<Throwable> failure = new CompletableFuture<>();
        CompletableFuture<Boolean> interrupted = new CompletableFuture<>();
        Thread worker = Thread.ofPlatform().daemon().start(() -> {
            try {
                service.requestApprovalBlocking("test", RiskLevel.HIGH, "test", "{}", "test", 30);
                failure.complete(null);
            } catch (Throwable e) {
                failure.complete(e);
            } finally {
                interrupted.complete(Thread.currentThread().isInterrupted());
            }
        });
        try {
            assertTrue(waiting.await(2, TimeUnit.SECONDS));
            worker.interrupt();
            assertInstanceOf(CancellationException.class, failure.get(2, TimeUnit.SECONDS));
            assertTrue(interrupted.get(2, TimeUnit.SECONDS));
            assertTrue(service.listPendingApprovals().isEmpty());
            assertTrue(ui.isDone(), "Cancellation must dismiss the pending dialog");
            assertFalse(ui.join());
            ui.complete(true);
            assertEquals("REJECTED", service.listAllApprovals(10).getFirst().status());
        } finally {
            worker.interrupt();
            worker.join(2000);
        }
    }

    @Test
    void toolCancellationIsNotAnExecutionError() {
        PermissionManager permissions = mock(PermissionManager.class);
        when(permissions.authorize(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new PermissionManager.AuthorizationDecision(true, "test", RiskLevel.LOW));
        ToolCallingEngine engine = new ToolCallingEngine(permissions);
        engine.registerTool(new ToolCallingEngine.ToolDefinition("test", "test", "test", "{}", args -> {
            throw new CancellationException("cancelled");
        }));
        var request = new ToolCallingEngine.ToolCallRequest("test", Map.of(), "{}");
        assertThrows(CancellationException.class, () -> engine.executeToolCall(request, "test"));
        clearInvocations(permissions);
        try (TaskCancellation scope = new TaskCancellation()) {
            scope.cancel();
            assertThrows(CancellationException.class, () -> engine.executeToolCall(request, "test"));
            verifyNoInteractions(permissions);
        }
    }
}
