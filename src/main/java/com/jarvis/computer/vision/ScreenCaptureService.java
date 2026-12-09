package com.jarvis.computer.vision;

import com.jarvis.computer.OSAdapter.CommandOutcome;
import com.jarvis.computer.OSAdapterRegistry;
import com.jarvis.security.PermissionManager;

import javax.imageio.ImageIO;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Captures active screen or selected region on-demand with visible capture state tracking.
 * Never performs continuous background recording, and only saves to screenshot history when explicitly requested.
 */
public class ScreenCaptureService {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneId.systemDefault());

    public record CaptureResult(
            boolean success,
            Path imagePath,
            int width,
            int height,
            String base64Png,
            boolean savedToHistory,
            String message
    ) {
    }

    private final OSAdapterRegistry adapterRegistry;
    private final PermissionManager permissionManager;
    private final Path savedScreenshotsDir;
    private final AtomicBoolean captureInProgress = new AtomicBoolean(false);
    private final List<Path> savedHistory = Collections.synchronizedList(new ArrayList<>());

    public ScreenCaptureService(OSAdapterRegistry adapterRegistry, PermissionManager permissionManager) {
        this(adapterRegistry, permissionManager,
                Path.of(System.getProperty("user.home", "."), ".jarvis", "screenshots"));
    }

    public ScreenCaptureService(OSAdapterRegistry adapterRegistry, PermissionManager permissionManager, Path savedScreenshotsDir) {
        this.adapterRegistry = adapterRegistry;
        this.permissionManager = permissionManager;
        this.savedScreenshotsDir = savedScreenshotsDir;
    }

    public CaptureResult captureFullScreen(boolean saveToHistory, String actor) {
        return captureInternal(null, saveToHistory, actor);
    }

    public CaptureResult captureRegion(int x, int y, int width, int height, boolean saveToHistory, String actor) {
        if (width <= 0 || height <= 0) {
            return new CaptureResult(false, null, 0, 0, "", false, "Invalid region dimensions");
        }
        return captureInternal(new Rectangle(Math.max(0, x), Math.max(0, y), width, height), saveToHistory, actor);
    }

    private CaptureResult captureInternal(Rectangle region, boolean saveToHistory, String actor) {
        var decision = permissionManager.authorize(
                "capture_screen",
                region == null ? "Capture full active screen" : "Capture screen region " + region.width + "x" + region.height,
                "{\"saveToHistory\":" + saveToHistory + "}",
                actor
        );
        if (!decision.permitted()) {
            return new CaptureResult(false, null, 0, 0, "", false, decision.reason());
        }

        captureInProgress.set(true);
        try {
            Path targetFile;
            if (saveToHistory) {
                Files.createDirectories(savedScreenshotsDir);
                targetFile = savedScreenshotsDir.resolve("jarvis_capture_" + TS_FMT.format(Instant.now()) + ".png");
            } else {
                targetFile = Files.createTempFile("jarvis_ephemeral_screen_", ".png");
                targetFile.toFile().deleteOnExit();
            }

            BufferedImage image = null;
            if (!GraphicsEnvironment.isHeadless()) {
                try {
                    Robot robot = new Robot();
                    Rectangle bounds = region != null ? region : new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
                    image = robot.createScreenCapture(bounds);
                    ImageIO.write(image, "png", targetFile.toFile());
                } catch (Exception ignored) {
                    // Fallback to platform CLI screen capture (scrot / screencapture / PowerShell)
                }
            }

            if (image == null) {
                CommandOutcome cliCapture = adapterRegistry.current().captureScreenToFile(targetFile);
                if (!cliCapture.success() || !Files.exists(targetFile)) {
                    return new CaptureResult(false, null, 0, 0, "", false,
                            "Screen capture unavailable in current display session (" + cliCapture.summary() + ")");
                }
                image = ImageIO.read(targetFile.toFile());
                if (region != null && image != null) {
                    int rx = Math.min(region.x, Math.max(0, image.getWidth() - 1));
                    int ry = Math.min(region.y, Math.max(0, image.getHeight() - 1));
                    int rw = Math.min(region.width, image.getWidth() - rx);
                    int rh = Math.min(region.height, image.getHeight() - ry);
                    image = image.getSubimage(rx, ry, rw, rh);
                    ImageIO.write(image, "png", targetFile.toFile());
                }
            }

            if (image == null) {
                return new CaptureResult(false, null, 0, 0, "", false, "Captured image could not be decoded");
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(image, "png", baos);
            String b64 = Base64.getEncoder().encodeToString(baos.toByteArray());

            if (saveToHistory) {
                savedHistory.add(targetFile);
            }

            return new CaptureResult(
                    true,
                    targetFile,
                    image.getWidth(),
                    image.getHeight(),
                    b64,
                    saveToHistory,
                    "Captured " + image.getWidth() + "x" + image.getHeight() + " screen image"
            );
        } catch (IOException e) {
            return new CaptureResult(false, null, 0, 0, "", false, "Screen capture I/O error: " + e.getMessage());
        } finally {
            captureInProgress.set(false);
        }
    }

    public boolean isCaptureInProgress() {
        return captureInProgress.get();
    }

    public List<Path> savedHistory() {
        return List.copyOf(savedHistory);
    }
}
