package com.jarvis.computer.vision;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Extracts real visible text from images using Tesseract OCR (`tesseract <image> stdout -l eng+ind`).
 */
public class OCRService {

    public record OCRResult(boolean success, String extractedText, String engineMessage) {
    }

    private final String tesseractBinary;

    public OCRService() {
        this("tesseract");
    }

    public OCRService(String tesseractBinary) {
        this.tesseractBinary = tesseractBinary;
    }

    public boolean isAvailable() {
        try {
            Process p = new ProcessBuilder(tesseractBinary, "--version").start();
            return p.waitFor(4, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    public OCRResult extractText(Path imagePath) {
        if (imagePath == null || !Files.exists(imagePath)) {
            return new OCRResult(false, "", "Image file does not exist for OCR");
        }
        // Try bilingual eng+ind first, then fallback to eng
        OCRResult bilingual = invokeTesseract(imagePath, "eng+ind");
        if (bilingual.success()) {
            return bilingual;
        }
        return invokeTesseract(imagePath, "eng");
    }

    private OCRResult invokeTesseract(Path imagePath, String langSpec) {
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    tesseractBinary,
                    imagePath.toAbsolutePath().toString(),
                    "stdout",
                    "-l",
                    langSpec
            );
            Process proc = pb.start();
            boolean done = proc.waitFor(15, TimeUnit.SECONDS);
            if (!done) {
                proc.destroyForcibly();
                return new OCRResult(false, "", "Tesseract OCR timed out");
            }
            String stdout = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            String stderr = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (proc.exitValue() == 0) {
                return new OCRResult(true, stdout, "Tesseract OCR (" + langSpec + ") extracted " + stdout.length() + " chars");
            }
            return new OCRResult(false, "", "Tesseract OCR exited with " + proc.exitValue() + ": " + stderr);
        } catch (IOException e) {
            return new OCRResult(false, "", "Tesseract binary ('" + tesseractBinary + "') not installed: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new OCRResult(false, "", "OCR interrupted");
        }
    }
}
