package com.jarvis.automation;

import com.jarvis.computer.OSAdapter.CommandOutcome;
import com.jarvis.computer.SystemControlService;
import com.jarvis.computer.vision.ScreenCaptureService;
import com.jarvis.security.PermissionManager;
import com.jarvis.util.OSDetector;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Registry of verifiable workflow step handlers. Arbitrary shell execution is forbidden unless
 * explicitly routed through HIGH-risk confirmation via `run_shell_command`.
 */
public class TaskRegistry {

    public record StepOutcome(boolean success, String verifiedDetail) {
    }

    private final Map<String, Function<Map<String, Object>, StepOutcome>> handlers = new LinkedHashMap<>();
    private volatile BiConsumer<String, String> notificationSink;

    public TaskRegistry(long userId,
                        SystemControlService systemControl,
                        ScreenCaptureService screenCapture,
                        PermissionManager permissionManager) {
        registerBuiltInHandlers(userId, systemControl, screenCapture, permissionManager);
    }

    public void setNotificationSink(BiConsumer<String, String> sink) {
        this.notificationSink = sink;
    }

    public void register(String actionType, Function<Map<String, Object>, StepOutcome> handler) {
        handlers.put(actionType.toUpperCase(), handler);
    }

    public List<String> registeredActionTypes() {
        return List.copyOf(handlers.keySet());
    }

    public StepOutcome executeAction(String actionType, Map<String, Object> params) {
        Function<Map<String, Object>, StepOutcome> fn = handlers.get(actionType.toUpperCase());
        if (fn == null) {
            return new StepOutcome(false, "Unsupported workflow action type: " + actionType);
        }
        return fn.apply(params == null ? Map.of() : params);
    }

    private void registerBuiltInHandlers(long userId,
                                         SystemControlService systemControl,
                                         ScreenCaptureService screenCapture,
                                         PermissionManager permissionManager) {
        register("OPEN_APP", params -> {
            String app = String.valueOf(params.getOrDefault("app", ""));
            CommandOutcome out = systemControl.launcher().launchApplication(userId, app, "WORKFLOW");
            return new StepOutcome(out.success(), out.summary());
        });

        register("OPEN_PROJECT", params -> {
            String project = String.valueOf(params.getOrDefault("project", ""));
            CommandOutcome out = systemControl.launcher().openProject(userId, project, "WORKFLOW");
            return new StepOutcome(out.success(), out.summary());
        });

        register("OPEN_FOLDER", params -> {
            String path = String.valueOf(params.getOrDefault("path", "${user.home}"));
            CommandOutcome out = systemControl.launcher().openStandardFolder(path, "WORKFLOW");
            return new StepOutcome(out.success(), out.summary());
        });

        register("OPEN_URL", params -> {
            String url = String.valueOf(params.getOrDefault("url", ""));
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                return new StepOutcome(false, "URL must start with http:// or https://");
            }
            CommandOutcome out = systemControl.adapters().current().openPathOrUrl(url);
            return new StepOutcome(out.success(), out.summary());
        });

        register("CREATE_FOLDER", params -> {
            String path = OSDetector.expandUserPath(String.valueOf(params.getOrDefault("path", "")));
            var res = systemControl.files().createFolder(Path.of(path), "WORKFLOW");
            return new StepOutcome(res.success(), res.message());
        });

        register("COPY_FILE", params -> {
            String src = OSDetector.expandUserPath(String.valueOf(params.getOrDefault("source", "")));
            String dst = OSDetector.expandUserPath(String.valueOf(params.getOrDefault("destination", "")));
            var res = systemControl.files().copyFile(Path.of(src), Path.of(dst), "WORKFLOW");
            return new StepOutcome(res.success(), res.message());
        });

        register("SET_VOLUME", params -> {
            int pct = Integer.parseInt(String.valueOf(params.getOrDefault("percent", "50")));
            CommandOutcome out = systemControl.volume().setVolume(pct, "WORKFLOW");
            return new StepOutcome(out.success(), out.summary());
        });

        register("CHECK_PORT", params -> {
            String host = String.valueOf(params.getOrDefault("host", "127.0.0.1"));
            int port = Integer.parseInt(String.valueOf(params.getOrDefault("port", "5432")));
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 1500);
                return new StepOutcome(true, "Verified TCP port " + host + ":" + port + " is accepting connections");
            } catch (Exception e) {
                return new StepOutcome(false, "TCP port " + host + ":" + port + " unreachable (" + e.getMessage() + ")");
            }
        });

        register("SYSTEM_SNAPSHOT", params -> {
            var telemetry = systemControl.systemInfo().captureTelemetry();
            return new StepOutcome(true, telemetry.formattedSummary());
        });

        register("CAPTURE_SCREEN", params -> {
            boolean save = Boolean.parseBoolean(String.valueOf(params.getOrDefault("save", "false")));
            var cap = screenCapture.captureFullScreen(save, "WORKFLOW");
            return new StepOutcome(cap.success(), cap.message());
        });

        register("NOTIFY", params -> {
            String title = String.valueOf(params.getOrDefault("title", "JARVIS Automation"));
            String message = String.valueOf(params.getOrDefault("message", "Step completed."));
            BiConsumer<String, String> sink = this.notificationSink;
            if (sink != null) {
                sink.accept(title, message);
            }
            return new StepOutcome(true, "Dispatched notification: " + title + " — " + message);
        });

        register("APPROVED_SHELL", params -> {
            String cmd = String.valueOf(params.getOrDefault("command", ""));
            if (cmd.isBlank()) {
                return new StepOutcome(false, "Empty command");
            }
            var decision = permissionManager.authorize(
                    "run_shell_command",
                    "Execute workflow shell command: " + cmd,
                    "{\"command\":\"" + cmd + "\"}",
                    "WORKFLOW"
            );
            if (!decision.permitted()) {
                return new StepOutcome(false, decision.reason());
            }
            try {
                List<String> shellCmd = OSDetector.isWindows()
                        ? List.of("powershell.exe", "-NoProfile", "-Command", cmd)
                        : List.of("bash", "-lc", cmd);
                Process proc = new ProcessBuilder(shellCmd).start();
                boolean done = proc.waitFor(20, TimeUnit.SECONDS);
                if (!done) {
                    proc.destroyForcibly();
                    return new StepOutcome(false, "Command timed out after 20s");
                }
                String out = new String(proc.getInputStream().readAllBytes()).trim();
                String err = new String(proc.getErrorStream().readAllBytes()).trim();
                boolean ok = proc.exitValue() == 0;
                return new StepOutcome(ok, ok ? ("Exit 0: " + out) : ("Exit " + proc.exitValue() + ": " + err));
            } catch (Exception e) {
                return new StepOutcome(false, "Command failed: " + e.getMessage());
            }
        });
    }
}
