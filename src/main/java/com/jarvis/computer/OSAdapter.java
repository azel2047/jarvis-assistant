package com.jarvis.computer;

import com.jarvis.util.OSPlatform;

import java.nio.file.Path;
import java.util.List;

public interface OSAdapter {

    record CommandOutcome(boolean success, int exitCode, String stdout, String stderr) {
        public String summary() {
            if (success) {
                return stdout == null || stdout.isBlank() ? "Completed (exit 0)" : stdout.trim();
            }
            String err = (stderr != null && !stderr.isBlank()) ? stderr.trim() : (stdout != null ? stdout.trim() : "");
            return "Failed (exit " + exitCode + "): " + err;
        }
    }

    OSPlatform platform();

    CommandOutcome openApplication(String appNameOrPath, List<String> args);

    CommandOutcome openPathOrUrl(String pathOrUrl);

    CommandOutcome setVolumePercent(int percent);

    int getVolumePercent();

    CommandOutcome setMuted(boolean muted);

    CommandOutcome mediaControl(String action);

    CommandOutcome lockWorkstation();

    String getActiveWindowTitle();

    CommandOutcome closeActiveWindow();

    CommandOutcome captureScreenToFile(Path targetPng);
}
