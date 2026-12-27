package com.jarvis.computer;

import com.jarvis.computer.DesktopSessionService.ActionPlan;
import com.jarvis.computer.DesktopSessionService.ImageBounds;
import com.jarvis.security.ActionApprovalService;
import com.jarvis.security.AuditLogService;
import com.jarvis.security.PermissionManager;
import com.jarvis.security.PromptInjectionGuard;
import com.jarvis.security.SecretManager;
import com.jarvis.security.ToolPermissionRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DesktopSessionServiceTest {

    private static final ImageBounds DEFAULT = new ImageBounds(0, 0, 1440, 900, 1.0);

    @TempDir
    Path tempDir;

    @Test
    void rejectsUnknownActionsAndMissingFields() {
        assertThrows(IllegalArgumentException.class, () -> DesktopSessionService.plan(Map.of(), DEFAULT, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "shell"), DEFAULT, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "click", "x", 10), DEFAULT, null));
    }

    @Test
    void validatesCoordinatesAgainstDisplayAndProtectedPanel() {
        ActionPlan ok = DesktopSessionService.plan(Map.of("action", "click", "x", 12, "y", 34), DEFAULT, null);
        assertEquals("click", ok.action());
        assertEquals(12, ok.x());
        assertEquals(34, ok.y());

        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "click", "x", -1, "y", 10), DEFAULT, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "click", "x", 1440, "y", 10), DEFAULT, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "click", "x", 10.5, "y", 10), DEFAULT, null));

        Rectangle panel = new Rectangle(100, 100, 400, 300);
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "click", "x", 200, "y", 200), DEFAULT, panel));
        ActionPlan outside = DesktopSessionService.plan(Map.of("action", "click", "x", 50, "y", 50), DEFAULT, panel);
        assertEquals(50, outside.x());
    }

    @Test
    void clampsScrollAmount() {
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "scroll", "x", 5, "y", 5, "amount", 0), DEFAULT, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "scroll", "x", 5, "y", 5, "amount", 11), DEFAULT, null));
        ActionPlan plan = DesktopSessionService.plan(Map.of("action", "scroll", "x", 5, "y", 5, "amount", -3), DEFAULT, null);
        assertEquals(-3, plan.amount());
    }

    @Test
    void enforcesKeyAllowlist() {
        ActionPlan enter = DesktopSessionService.plan(Map.of("action", "key", "key", "enter"), DEFAULT, null);
        assertEquals("ENTER", enter.keyName());
        assertTrue(enter.keyCode() > 0);
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "key", "key", "F12"), DEFAULT, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "key", "key", "META"), DEFAULT, null));
    }

    @Test
    void limitsTypedTextToPrintableAscii() {
        ActionPlan plan = DesktopSessionService.plan(Map.of("action", "type_text", "text", "hi there"), DEFAULT, null);
        assertEquals("hi there", plan.text());

        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "type_text", "text", "line\r\nbreak"), DEFAULT, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "type_text", "text", "tabs\there"), DEFAULT, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "type_text", "text", "kopi " + "\u00e9"), DEFAULT, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "type_text", "text", ""), DEFAULT, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "type_text", "text", "x".repeat(257)), DEFAULT, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopSessionService.plan(Map.of("action", "type_text", "text", 42), DEFAULT, null));
    }

    @Test
    void summaryDescribesTargetWithoutLeakingTypedText() {
        String secretLike = "correct horse battery staple";
        ActionPlan plan = DesktopSessionService.plan(Map.of("action", "type_text", "text", secretLike), DEFAULT, null);
        String summary = DesktopSessionService.describe(plan, "Notes");
        assertTrue(summary.contains("Notes"));
        assertTrue(summary.contains(String.valueOf(secretLike.length())));
        assertFalse(summary.contains(secretLike));
    }

    @Test
    void performWithoutLiveSessionIsBlockedAndNeverReachesApproval() {
        DesktopSessionService service = newService();
        String result = service.perform(Map.of("action", "click", "x", 10, "y", 10, "observation_id", "obs-1"));
        assertTrue(result.startsWith("BLOCKED:"));
        assertFalse(service.isActive());
        assertTrue(service.status().contains("off"));
        service.stop();
    }

    @Test
    void lifecycleGuardsRejectInactiveSession() {
        DesktopSessionService service = newService();
        assertFalse(service.isActive());
        assertFalse(service.isPaused());
        assertThrows(IllegalStateException.class, service::observe);
        assertThrows(IllegalStateException.class, service::pause);
        assertThrows(IllegalStateException.class, service::resume);
        assertThrows(IllegalArgumentException.class, () -> new DesktopSessionService(null));
    }

    @Test
    void protectedRegionOnlyAppliesWhenPositiveSize() {
        DesktopSessionService service = newService();
        service.setProtectedRegion(new Rectangle(1, 2, 3, 4));
        assertTrue(service.status().contains("1,2 3x4"));
        service.setProtectedRegion(new Rectangle(5, 5, 0, 10));
        assertTrue(service.status().contains("Protected panel: none"));
    }

    private DesktopSessionService newService() {
        SecretManager secrets = new SecretManager(tempDir.resolve("vault.enc.json"));
        AuditLogService audit = new AuditLogService(null, secrets);
        PermissionManager permissions = new PermissionManager(
                new ToolPermissionRegistry(null),
                new ActionApprovalService(null, secrets, audit),
                audit,
                new PromptInjectionGuard());
        return new DesktopSessionService(permissions);
    }
}
