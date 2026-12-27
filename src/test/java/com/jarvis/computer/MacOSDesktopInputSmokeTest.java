package com.jarvis.computer;

import com.jarvis.security.ActionApprovalService;
import com.jarvis.security.AuditLogService;
import com.jarvis.security.PermissionManager;
import com.jarvis.security.PromptInjectionGuard;
import com.jarvis.security.SecretManager;
import com.jarvis.security.ToolPermissionRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JFrame;
import javax.swing.JTextField;
import java.awt.Robot;
import java.awt.event.InputEvent;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Opt-in test that types only into its own focused Swing field. Never targets an external application. */
@EnabledIfSystemProperty(named = "jarvis.test.macosRobot", matches = "true")
class MacOSDesktopInputSmokeTest {
    @TempDir Path tempDir;

    @Test
    void capturesAndTypesOnlyIntoOwnedWindow() throws Exception {
        assertTrue(System.getProperty("os.name", "").toLowerCase().contains("mac"), "macOS only");
        assertFalse(GraphicsEnvironment.isHeadless(), "requires an interactive desktop");

        SecretManager secrets = new SecretManager(tempDir.resolve("vault.json"));
        AuditLogService audit = new AuditLogService(null, secrets);
        PermissionManager permissions = new PermissionManager(
                new ToolPermissionRegistry(null),
                new ActionApprovalService(null, secrets, audit), audit, new PromptInjectionGuard());
        permissions.setApprovalTimeoutSeconds(5);

        AtomicBoolean approved = new AtomicBoolean();
        permissions.approvalService().setInteractiveApprovalHandler(approval -> {
            approved.set(true);
            return java.util.concurrent.CompletableFuture.completedFuture(true);
        });

        OSAdapterRegistry adapters = new OSAdapterRegistry();
        DesktopSessionService service = new DesktopSessionService(permissions, adapters);
        JFrame frame = new JFrame("JARVIS Robot isolated test");
        JTextField field = new JTextField(24);
        try {
            EventQueue.invokeAndWait(() -> {
                frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
                frame.add(field);
                frame.pack();
                frame.setLocation(50, 50);
                frame.setAlwaysOnTop(true);
                frame.setVisible(true);
                frame.toFront();
                frame.requestFocus();
            });
            Thread.sleep(500);
            EventQueue.invokeAndWait(() -> field.requestFocusInWindow());
            Robot focusRobot = new Robot();
            for (int i = 0; i < 30 && !field.isFocusOwner(); i++) {
                focusRobot.mouseMove(frame.getX() + frame.getWidth() / 2, frame.getY() + frame.getHeight() / 2);
                focusRobot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
                focusRobot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
                Thread.sleep(100);
            }
            assertTrue(field.isFocusOwner(), "isolated test field must own focus; grant JDK Accessibility permission if focus is denied");

            service.start();
            DesktopSessionService.Observation observation = service.observe();
            assertNotNull(observation.imageBase64());
            assertFalse(observation.imageBase64().isBlank());
            assertTrue(observation.activeWindowTitle() != null && !observation.activeWindowTitle().isBlank()
                            && !observation.activeWindowTitle().startsWith("Unknown"),
                    "captured active application must be identifiable");
            // MacOSAdapter reports the foreground process name, not the focused window title;
            // this test therefore keeps the target field in the same Java process.

            String result = service.perform(Map.of(
                    "action", "type_text", "text", "JARVIS macOS Robot smoke", "observation_id", observation.id()));
            assertTrue(approved.get(), "input requires the HIGH-risk approval path");
            assertTrue(result.startsWith("OK:"), result);
            EventQueue.invokeAndWait(() -> { });
            assertEquals("JARVIS macOS Robot smoke", field.getText());
        } finally {
            service.stop();
            EventQueue.invokeAndWait(frame::dispose);
        }
    }
}
