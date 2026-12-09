package com.jarvis.computer;

import com.jarvis.util.OSPlatform;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * macOS adapter utilizing AppleScript (osascript), `open -a`, Shortcuts (`shortcuts`), and `screencapture`.
 */
public class MacOSAdapter implements OSAdapter {

    @Override
    public OSPlatform platform() {
        return OSPlatform.MACOS;
    }

    @Override
    public CommandOutcome openApplication(String appNameOrPath, List<String> args) {
        List<String> cmd = new ArrayList<>(List.of("open", "-a", appNameOrPath));
        if (args != null && !args.isEmpty()) {
            cmd.add("--args");
            cmd.addAll(args);
        }
        return ProcessRunner.run(cmd, 8);
    }

    @Override
    public CommandOutcome openPathOrUrl(String pathOrUrl) {
        return ProcessRunner.run(List.of("open", pathOrUrl), 8);
    }

    @Override
    public CommandOutcome setVolumePercent(int percent) {
        int clamped = Math.max(0, Math.min(100, percent));
        return ProcessRunner.run(List.of("osascript", "-e", "set volume output volume " + clamped), 5);
    }

    @Override
    public int getVolumePercent() {
        CommandOutcome res = ProcessRunner.run(List.of("osascript", "-e", "output volume of (get volume settings)"), 5);
        if (res.success()) {
            try {
                return Integer.parseInt(res.stdout().trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    @Override
    public CommandOutcome setMuted(boolean muted) {
        return ProcessRunner.run(List.of("osascript", "-e", "set volume output muted " + (muted ? "true" : "false")), 5);
    }

    @Override
    public CommandOutcome mediaControl(String action) {
        String script = switch (action.toUpperCase()) {
            case "NEXT" -> "tell application \"Music\" to next track";
            case "PREVIOUS" -> "tell application \"Music\" to previous track";
            default -> "tell application \"Music\" to playpause";
        };
        return ProcessRunner.run(List.of("osascript", "-e", script), 5);
    }

    @Override
    public CommandOutcome lockWorkstation() {
        return ProcessRunner.run(List.of("pmset", "displaysleepnow"), 5);
    }

    @Override
    public String getActiveWindowTitle() {
        String script = "tell application \"System Events\" to get name of first application process whose frontmost is true";
        CommandOutcome res = ProcessRunner.run(List.of("osascript", "-e", script), 4);
        return res.success() ? res.stdout().trim() : "Unknown macOS Application";
    }

    @Override
    public CommandOutcome closeActiveWindow() {
        String app = getActiveWindowTitle();
        if (app.isBlank() || app.startsWith("Unknown") || app.toLowerCase().contains("java")) {
            return new CommandOutcome(false, 1, "", "Refusing to terminate unknown or host JARVIS window");
        }
        String sanitizedApp = app.replace("\\", "").replace("\"", "").replaceAll("[\\r\\n]", "").trim();
        return ProcessRunner.run(List.of("osascript", "-e", "tell application \"" + sanitizedApp + "\" to quit"), 5);
    }

    @Override
    public CommandOutcome captureScreenToFile(Path targetPng) {
        return ProcessRunner.run(List.of("screencapture", "-x", targetPng.toAbsolutePath().toString()), 8);
    }

    public CommandOutcome runAppleShortcut(String shortcutName) {
        return ProcessRunner.run(List.of("shortcuts", "run", shortcutName), 15);
    }
}
