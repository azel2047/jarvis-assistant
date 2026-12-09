package com.jarvis.ui.views;

import com.jarvis.computer.vision.ScreenCaptureService.CaptureResult;
import com.jarvis.core.JarvisCore;
import com.jarvis.ui.JarvisAsync;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

/**
 * SCREEN 6 — COMPUTER VISION & SCREEN INTELLIGENCE
 * On-demand screen or region capture (never continuous background capture), Tesseract OCR,
 * grounded error/UI diagnosis, active window context, and opt-in screenshot history.
 */
public class ComputerVisionView extends BorderPane {

    private final JarvisCore core;
    private final Label activeWindowLabel;
    private final Label capturePrivacyIndicator;
    private final ImageView previewImageView;
    private final TextArea ocrOutputArea;
    private final TextArea visualAnalysisArea;
    private final ListView<String> savedHistoryList;
    private final CheckBox saveScreenshotCheck;

    public ComputerVisionView(JarvisCore core) {
        this.core = core;
        setPadding(new Insets(18));

        Label title = new Label("COMPUTER VISION & SCREEN INTELLIGENCE");
        title.getStyleClass().add("screen-title");
        Label sub = new Label("On-demand screen capture, bilingual Tesseract OCR (eng+ind), and grounded error diagnostics");
        sub.getStyleClass().add("screen-subtitle");

        this.capturePrivacyIndicator = new Label("SCREEN CAPTURE: IDLE (ON-DEMAND ONLY)");
        capturePrivacyIndicator.getStyleClass().add("badge-pill");

        this.activeWindowLabel = new Label("Active Window: " + core.systemControl().windows().activeWindowTitle());
        activeWindowLabel.getStyleClass().add("muted-label");

        VBox topHeader = new VBox(4, title, sub, new HBox(14, capturePrivacyIndicator, activeWindowLabel));
        BorderPane.setMargin(topHeader, new Insets(0, 0, 12, 0));
        setTop(topHeader);

        // Capture Controls
        this.saveScreenshotCheck = new CheckBox("Explicitly Save Screenshot to History");
        saveScreenshotCheck.setSelected(false);

        Button btnFullCapture = new Button("Capture Full Screen & Run OCR");
        btnFullCapture.setId("btnCaptureScreen");
        btnFullCapture.getStyleClass().add("primary-button");
        btnFullCapture.setOnAction(e -> captureAndOcr(null));

        TextField regX = new TextField("0");
        regX.setPrefWidth(60);
        TextField regY = new TextField("0");
        regY.setPrefWidth(60);
        TextField regW = new TextField("640");
        regW.setPrefWidth(70);
        TextField regH = new TextField("480");
        regH.setPrefWidth(70);

        this.ocrOutputArea = new TextArea();
        ocrOutputArea.setEditable(false);
        ocrOutputArea.setWrapText(true);
        ocrOutputArea.setPromptText("Extracted OCR text will appear here...");
        VBox.setVgrow(ocrOutputArea, Priority.ALWAYS);

        Button btnRegionCapture = new Button("Capture Region");
        btnRegionCapture.setOnAction(e -> {
            try {
                int[] rect = {
                        Integer.parseInt(regX.getText().trim()),
                        Integer.parseInt(regY.getText().trim()),
                        Integer.parseInt(regW.getText().trim()),
                        Integer.parseInt(regH.getText().trim())
                };
                captureAndOcr(rect);
            } catch (NumberFormatException ex) {
                ocrOutputArea.setText("Enter numeric X, Y, Width, Height values for region capture.");
            }
        });

        HBox captureBar = new HBox(10, btnFullCapture, new Label("Region X/Y/W/H:"), regX, regY, regW, regH, btnRegionCapture, saveScreenshotCheck);
        captureBar.setAlignment(Pos.CENTER_LEFT);

        this.previewImageView = new ImageView();
        previewImageView.setPreserveRatio(true);
        previewImageView.setFitWidth(420);
        previewImageView.setFitHeight(230);

        TextField questionField = new TextField("JARVIS, kenapa error ini?");
        HBox.setHgrow(questionField, Priority.ALWAYS);
        Button btnAnalyze = new Button("Analyze Visible Content");
        btnAnalyze.getStyleClass().add("primary-button");
        btnAnalyze.setOnAction(e -> runVisualQuestion(questionField.getText()));

        this.visualAnalysisArea = new TextArea();
        visualAnalysisArea.setEditable(false);
        visualAnalysisArea.setWrapText(true);
        visualAnalysisArea.setPrefRowCount(7);

        VBox centerPanel = new VBox(10,
                captureBar,
                previewImageView,
                new Label("EXTRACTED OCR TEXT (Tesseract Available: " + core.ocrService().isAvailable() + ")"),
                ocrOutputArea,
                new Label("GROUNDED VISUAL ANALYSIS"),
                new HBox(8, questionField, btnAnalyze),
                visualAnalysisArea
        );
        centerPanel.getStyleClass().add("surface-panel");
        setCenter(centerPanel);

        // Right: Explicitly Saved Screenshot History
        this.savedHistoryList = new ListView<>();
        VBox.setVgrow(savedHistoryList, Priority.ALWAYS);

        Button btnAnalyzeSaved = new Button("Inspect Selected Saved File");
        btnAnalyzeSaved.setOnAction(e -> {
            String sel = savedHistoryList.getSelectionModel().getSelectedItem();
            if (sel != null) {
                JarvisAsync.run(
                        () -> core.visualAnalysis().analyzeImageFile(Path.of(sel), questionField.getText()),
                        visualAnalysisArea::setText,
                        err -> visualAnalysisArea.setText("Failed inspecting image: " + err.getMessage())
                );
            }
        });

        VBox rightHistory = new VBox(10,
                new Label("SAVED SCREENSHOT HISTORY"),
                new Label("Only populated when 'Explicitly Save' is checked"),
                savedHistoryList,
                btnAnalyzeSaved
        );
        rightHistory.getStyleClass().add("surface-panel");
        rightHistory.setPrefWidth(290);
        BorderPane.setMargin(rightHistory, new Insets(0, 0, 0, 14));
        setRight(rightHistory);
    }

    private void captureAndOcr(int[] region) {
        boolean save = saveScreenshotCheck.isSelected();
        capturePrivacyIndicator.setText("SCREEN CAPTURE: CAPTURING NOW...");
        activeWindowLabel.setText("Active Window: " + core.systemControl().windows().activeWindowTitle());

        JarvisAsync.run(
                () -> {
                    CaptureResult cap = (region == null)
                            ? core.screenCapture().captureFullScreen(save, "VISION_UI")
                            : core.screenCapture().captureRegion(region[0], region[1], region[2], region[3], save, "VISION_UI");
                    String ocrText = "";
                    String ocrMsg = cap.message();
                    if (cap.success() && cap.imagePath() != null) {
                        var ocr = core.ocrService().extractText(cap.imagePath());
                        ocrText = ocr.extractedText();
                        ocrMsg = cap.message() + " • " + ocr.engineMessage();
                    }
                    return new VisionCaptureBundle(cap, ocrText, ocrMsg);
                },
                bundle -> {
                    capturePrivacyIndicator.setText("SCREEN CAPTURE: IDLE (ON-DEMAND ONLY)");
                    if (bundle.capture().success() && !bundle.capture().base64Png().isBlank()) {
                        byte[] bytes = Base64.getDecoder().decode(bundle.capture().base64Png());
                        previewImageView.setImage(new Image(new ByteArrayInputStream(bytes)));
                    }
                    ocrOutputArea.setText(bundle.ocrNote() + "\n\n" + bundle.ocrText());
                    refreshSavedHistory();
                },
                err -> {
                    capturePrivacyIndicator.setText("SCREEN CAPTURE: IDLE");
                    ocrOutputArea.setText("Capture failed: " + err.getMessage());
                }
        );
    }

    private void runVisualQuestion(String question) {
        capturePrivacyIndicator.setText("SCREEN CAPTURE: ANALYZING...");
        JarvisAsync.run(
                () -> core.visualAnalysis().analyzeLiveScreen(question, saveScreenshotCheck.isSelected(), "VISION_UI"),
                analysis -> {
                    capturePrivacyIndicator.setText("SCREEN CAPTURE: IDLE (ON-DEMAND ONLY)");
                    visualAnalysisArea.setText(analysis);
                    refreshSavedHistory();
                },
                err -> {
                    capturePrivacyIndicator.setText("SCREEN CAPTURE: IDLE");
                    visualAnalysisArea.setText("Visual analysis error: " + err.getMessage());
                }
        );
    }

    private void refreshSavedHistory() {
        List<String> paths = core.screenCapture().savedHistory().stream().map(Path::toString).toList();
        savedHistoryList.setItems(FXCollections.observableArrayList(paths));
    }

    private record VisionCaptureBundle(CaptureResult capture, String ocrText, String ocrNote) {
    }
}
