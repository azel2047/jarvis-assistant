package com.jarvis.computer.vision;

import com.jarvis.computer.WindowManager;
import com.jarvis.computer.vision.OCRService.OCRResult;
import com.jarvis.computer.vision.ScreenCaptureService.CaptureResult;

import java.nio.file.Files;
import java.nio.file.Path;

public class ScreenContextService {

    public record ScreenContextSnapshot(
            boolean captured,
            String activeWindowTitle,
            int width,
            int height,
            String ocrText,
            String base64Png,
            Path savedImagePath,
            String diagnosticNote
    ) {
    }

    private final ScreenCaptureService captureService;
    private final OCRService ocrService;
    private final WindowManager windowManager;

    public ScreenContextService(ScreenCaptureService captureService, OCRService ocrService, WindowManager windowManager) {
        this.captureService = captureService;
        this.ocrService = ocrService;
        this.windowManager = windowManager;
    }

    public ScreenContextSnapshot captureAndInspect(boolean saveScreenshot, String actor) {
        String activeWindow = windowManager.activeWindowTitle();
        CaptureResult capture = captureService.captureFullScreen(saveScreenshot, actor);
        if (!capture.success()) {
            return new ScreenContextSnapshot(false, activeWindow, 0, 0, "", "", null, capture.message());
        }
        try {
            OCRResult ocr = ocrService.extractText(capture.imagePath());
            return new ScreenContextSnapshot(
                    true,
                    activeWindow,
                    capture.width(),
                    capture.height(),
                    ocr.extractedText(),
                    capture.base64Png(),
                    saveScreenshot ? capture.imagePath() : null,
                    ocr.engineMessage()
            );
        } finally {
            if (!saveScreenshot && capture.imagePath() != null) {
                try {
                    Files.deleteIfExists(capture.imagePath());
                } catch (Exception ignored) {
                }
            }
        }
    }

    public ScreenContextSnapshot inspectExistingImage(Path imagePath) {
        String activeWindow = windowManager.activeWindowTitle();
        OCRResult ocr = ocrService.extractText(imagePath);
        String b64 = "";
        try {
            if (imagePath != null && Files.exists(imagePath)) {
                b64 = java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(imagePath));
            }
        } catch (Exception ignored) {
        }
        return new ScreenContextSnapshot(
                ocr.success(),
                activeWindow,
                0,
                0,
                ocr.extractedText(),
                b64,
                imagePath,
                ocr.engineMessage()
        );
    }
}
