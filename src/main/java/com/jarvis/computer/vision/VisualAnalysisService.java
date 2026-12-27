package com.jarvis.computer.vision;

import com.jarvis.ai.AIProviderRegistry;
import com.jarvis.ai.LLMProvider;
import com.jarvis.computer.vision.ScreenContextService.ScreenContextSnapshot;
import com.jarvis.security.PromptInjectionGuard;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Analyzes visible UI and error dialogs strictly grounded in captured screen pixels and OCR text.
 * Supports bilingual queries (e.g., "JARVIS, kenapa error ini?" or "Analyze my screen").
 * Images and OCR stay local in every AI mode; no separate image-cloud consent exists.
 */
public class VisualAnalysisService {

    private final ScreenContextService screenContextService;
    private final AIProviderRegistry providerRegistry;
    private final PromptInjectionGuard injectionGuard;

    public VisualAnalysisService(ScreenContextService screenContextService,
                                 AIProviderRegistry providerRegistry,
                                 PromptInjectionGuard injectionGuard) {
        this.screenContextService = screenContextService;
        this.providerRegistry = providerRegistry;
        this.injectionGuard = injectionGuard;
    }

    public String analyzeLiveScreen(String userQuestion, boolean saveScreenshot, String actor) {
        ScreenContextSnapshot snapshot = screenContextService.captureAndInspect(saveScreenshot, actor);
        if (!snapshot.captured()) {
            return "Unable to analyze screen because screen capture failed: " + snapshot.diagnosticNote();
        }
        return analyzeSnapshot(snapshot, userQuestion);
    }

    public String analyzeImageFile(Path imagePath, String userQuestion) {
        ScreenContextSnapshot snapshot = screenContextService.inspectExistingImage(imagePath);
        if (!snapshot.captured() && snapshot.ocrText().isBlank()) {
            return "Could not extract content from image: " + snapshot.diagnosticNote();
        }
        return analyzeSnapshot(snapshot, userQuestion);
    }

    public String analyzeSnapshot(ScreenContextSnapshot snapshot, String userQuestion) {
        String question = (userQuestion == null || userQuestion.isBlank())
                ? "Describe what is visible on screen and explain any errors."
                : userQuestion;

        var guardedOcr = injectionGuard.inspectUntrustedData("screen_ocr", snapshot.ocrText());
        String groundedPrompt = "You are analyzing an operator screen capture.\n"
                + "Active application/window: " + snapshot.activeWindowTitle() + "\n"
                + "Extracted OCR text:\n" + guardedOcr.sanitizedContent() + "\n\n"
                + "Operator question: " + question + "\n"
                + "Rule: Only make claims directly supported by the captured image or extracted OCR text.";

        if (providerRegistry != null && !snapshot.base64Png().isBlank()) {
            LLMProvider primary = providerRegistry.localProvider();
            if (primary != null) {
                try {
                    return primary.analyzeImage(groundedPrompt, snapshot.base64Png()).content();
                } catch (IOException ignored) {
                    // Fall through to grounded local OCR diagnostic analysis
                }
            }
        }

        return "Image analysis is local-only: separate image-cloud consent is not configured. "
                + "Using local OCR diagnostics because local image analysis is unavailable.\n"
                + buildDeterministicGroundedDiagnosis(snapshot);
    }

    private String buildDeterministicGroundedDiagnosis(ScreenContextSnapshot snapshot) {
        String ocr = snapshot.ocrText() == null ? "" : snapshot.ocrText().trim();
        StringBuilder report = new StringBuilder();
        report.append("Active Window: ").append(snapshot.activeWindowTitle()).append("\n");
        if (snapshot.width() > 0 && snapshot.height() > 0) {
            report.append("Resolution: ").append(snapshot.width()).append("x").append(snapshot.height()).append("\n");
        }

        if (ocr.isEmpty()) {
            report.append("Visible Text: No readable text was detected by OCR on the captured screen.");
            return report.toString();
        }

        List<String> findings = new ArrayList<>();
        String lower = ocr.toLowerCase(Locale.ROOT);

        if ((lower.contains("postgresql") || lower.contains("psql") || lower.contains("jdbc:postgresql") || lower.contains("5432"))
                && (lower.contains("connection refused") || lower.contains("rejected") || lower.contains("fatal") || lower.contains("failed"))) {
            findings.add("Your application is reporting a database connection failure. The connection appears to be rejected or refused by PostgreSQL. Verify the PostgreSQL server is running and accepting connections on the configured host/port.");
        }
        if (lower.contains("nullpointerexception")) {
            findings.add("Detected a Java NullPointerException in the visible output. Inspect the top stack frame for an uninitialized reference.");
        }
        if (lower.contains("syntaxerror") || lower.contains("compilation failure")) {
            findings.add("Detected a source compilation or syntax error in the visible text.");
        }
        if (lower.contains("401 unauthorized") || lower.contains("403 forbidden") || lower.contains("bad credentials")) {
            findings.add("Detected an HTTP authentication/authorization error (401/403). Check the configured credentials or token.");
        }
        if (lower.contains("outofmemoryerror") || lower.contains("no space left on device")) {
            findings.add("Detected a resource exhaustion error (memory or disk capacity).");
        }

        if (!findings.isEmpty()) {
            report.append("\nDiagnostic Analysis:\n");
            for (String f : findings) {
                report.append("• ").append(f).append("\n");
            }
        }

        String preview = ocr.length() > 500 ? ocr.substring(0, 500) + "..." : ocr;
        report.append("\nExtracted Screen Text (OCR):\n").append(preview);
        return report.toString();
    }
}
