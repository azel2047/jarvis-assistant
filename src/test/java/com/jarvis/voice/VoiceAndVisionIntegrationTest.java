package com.jarvis.voice;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.computer.OSAdapterRegistry;
import com.jarvis.computer.WindowManager;
import com.jarvis.computer.vision.OCRService;
import com.jarvis.computer.vision.ScreenCaptureService;
import com.jarvis.computer.vision.ScreenContextService;
import com.jarvis.computer.vision.VisualAnalysisService;
import com.jarvis.security.ActionApprovalService;
import com.jarvis.security.AuditLogService;
import com.jarvis.security.PermissionManager;
import com.jarvis.security.PromptInjectionGuard;
import com.jarvis.security.SecretManager;
import com.jarvis.security.ToolPermissionRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class VoiceAndVisionIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void pythonVoiceSidecarRespondsToJsonRpcHealthAndWhisperChecks() throws Exception {
        try (VoiceSidecarClient sidecar = new VoiceSidecarClient(Path.of("voice-engine/jarvis_voice_daemon.py"))) {
            assertNotNull(sidecar.pythonBinary());
            assertFalse(sidecar.pythonBinary().isBlank());
            JsonNode health = sidecar.sendRequest("health", Map.of(), 5);
            assertTrue(health.path("ok").asBoolean(false));
            assertTrue(health.has("openWakeWord"));
        }
    }

    @Test
    void tesseractOcrAndVisualAnalysisDiagnosePostgresErrorImageAccurately() throws Exception {
        OCRService ocr = new OCRService();
        if (!ocr.isAvailable()) {
            return;
        }

        // Render a crisp diagnostic screenshot image containing a PostgreSQL connection failure
        BufferedImage img = new BufferedImage(880, 180, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 880, 180);
        g.setColor(Color.BLACK);
        g.setFont(new Font("SansSerif", Font.BOLD, 24));
        g.drawString("FATAL: PostgreSQL connection refused at 127.0.0.1:5432", 30, 95);
        g.dispose();

        Path png = tempDir.resolve("pg_error_screen.png");
        ImageIO.write(img, "png", png.toFile());

        var ocrResult = ocr.extractText(png);
        assertTrue(ocrResult.success());
        assertTrue(ocrResult.extractedText().toLowerCase().contains("postgresql"));

        SecretManager sm = new SecretManager(tempDir.resolve("vault.json"));
        AuditLogService audit = new AuditLogService(null, sm);
        PermissionManager pm = new PermissionManager(
                new ToolPermissionRegistry(null), new ActionApprovalService(null, sm, audit), audit, new PromptInjectionGuard()
        );
        OSAdapterRegistry osReg = new OSAdapterRegistry();
        ScreenContextService ctx = new ScreenContextService(
                new ScreenCaptureService(osReg, pm, tempDir), ocr, new WindowManager(osReg, pm)
        );
        VisualAnalysisService visual = new VisualAnalysisService(ctx, null, new PromptInjectionGuard());

        String answer = visual.analyzeImageFile(png, "JARVIS, kenapa error ini?");
        assertTrue(answer.contains("database connection failure"));
        assertTrue(answer.contains("PostgreSQL"));
    }
}
