package com.jarvis.computer;

import com.jarvis.util.OSPlatform;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Linux desktop adapter utilizing xdg-open, PulseAudio/ALSA (pactl/amixer), D-Bus MPRIS,
 * X11 window tools (xdotool/wmctrl), loginctl, and scrot.
 */
public class LinuxAdapter implements OSAdapter {

    private static final Pattern PERCENT_PATTERN = Pattern.compile("(\\d{1,3})%");

    @Override
    public OSPlatform platform() {
        return OSPlatform.LINUX;
    }

    @Override
    public CommandOutcome openApplication(String appNameOrPath, List<String> args) {
        List<String> cmd = new ArrayList<>();
        cmd.add(appNameOrPath);
        if (args != null) {
            cmd.addAll(args);
        }
        return ProcessRunner.spawnDetached(cmd);
    }

    @Override
    public CommandOutcome openPathOrUrl(String pathOrUrl) {
        return ProcessRunner.spawnDetached(List.of("xdg-open", pathOrUrl));
    }

    @Override
    public CommandOutcome setVolumePercent(int percent) {
        int clamped = Math.max(0, Math.min(100, percent));
        CommandOutcome pactl = ProcessRunner.run(List.of("pactl", "set-sink-volume", "@DEFAULT_SINK@", clamped + "%"), 4);
        if (pactl.success()) {
            return pactl;
        }
        return ProcessRunner.run(List.of("amixer", "sset", "Master", clamped + "%"), 4);
    }

    @Override
    public int getVolumePercent() {
        CommandOutcome pactl = ProcessRunner.run(List.of("pactl", "get-sink-volume", "@DEFAULT_SINK@"), 4);
        if (pactl.success()) {
            Matcher m = PERCENT_PATTERN.matcher(pactl.stdout());
            if (m.find()) {
                return Integer.parseInt(m.group(1));
            }
        }
        CommandOutcome amixer = ProcessRunner.run(List.of("amixer", "sget", "Master"), 4);
        if (amixer.success()) {
            Matcher m = PERCENT_PATTERN.matcher(amixer.stdout());
            if (m.find()) {
                return Integer.parseInt(m.group(1));
            }
        }
        return -1;
    }

    @Override
    public CommandOutcome setMuted(boolean muted) {
        CommandOutcome pactl = ProcessRunner.run(List.of("pactl", "set-sink-mute", "@DEFAULT_SINK@", muted ? "1" : "0"), 4);
        if (pactl.success()) {
            return pactl;
        }
        return ProcessRunner.run(List.of("amixer", "sset", "Master", muted ? "mute" : "unmute"), 4);
    }

    @Override
    public CommandOutcome mediaControl(String action) {
        String mprisMethod = switch (action.toUpperCase()) {
            case "NEXT" -> "Next";
            case "PREVIOUS" -> "Previous";
            case "PLAY" -> "Play";
            case "PAUSE" -> "Pause";
            default -> "PlayPause";
        };
        return ProcessRunner.run(List.of(
                "dbus-send", "--print-reply", "--dest=org.mpris.MediaPlayer2.spotify",
                "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player." + mprisMethod
        ), 4);
    }

    @Override
    public CommandOutcome lockWorkstation() {
        CommandOutcome loginctl = ProcessRunner.run(List.of("loginctl", "lock-session"), 4);
        if (loginctl.success()) {
            return loginctl;
        }
        return ProcessRunner.run(List.of("xdg-screensaver", "lock"), 4);
    }

    @Override
    public String getActiveWindowTitle() {
        CommandOutcome xdotool = ProcessRunner.run(List.of("xdotool", "getactivewindow", "getwindowname"), 3);
        if (xdotool.success() && !xdotool.stdout().isBlank()) {
            return xdotool.stdout().trim();
        }
        return "Linux Desktop Session";
    }

    @Override
    public CommandOutcome closeActiveWindow() {
        return ProcessRunner.run(List.of("xdotool", "getactivewindow", "windowclose"), 4);
    }

    @Override
    public CommandOutcome captureScreenToFile(Path targetPng) {
        return ProcessRunner.run(List.of("scrot", "-o", targetPng.toAbsolutePath().toString()), 6);
    }
}
