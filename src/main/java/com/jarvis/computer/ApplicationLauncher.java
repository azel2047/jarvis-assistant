package com.jarvis.computer;

import com.jarvis.computer.OSAdapter.CommandOutcome;
import com.jarvis.dao.ProjectTaskDao;
import com.jarvis.dao.SettingsDao;
import com.jarvis.model.ConfigModels.RegisteredApp;
import com.jarvis.model.Project;
import com.jarvis.security.PermissionManager;
import com.jarvis.util.OSDetector;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Launches registered favorite applications, discovered platform binaries, project workspaces, and user folders,
 * verifying actual launch execution.
 */
public class ApplicationLauncher {

    private static final Map<String, List<String>> PLATFORM_COMMON_BINARIES = Map.ofEntries(
            Map.entry("google chrome", List.of("google-chrome", "chromium-browser", "chromium", "Google Chrome")),
            Map.entry("chrome", List.of("google-chrome", "chromium", "Google Chrome")),
            Map.entry("krom", List.of("google-chrome", "chromium", "Google Chrome")),
            Map.entry("krome", List.of("google-chrome", "chromium", "Google Chrome")),
            Map.entry("google krom", List.of("google-chrome", "chromium", "Google Chrome")),
            Map.entry("firefox", List.of("firefox", "Firefox")),
            Map.entry("safari", List.of("Safari")),
            Map.entry("spotify", List.of("spotify", "Spotify")),
            Map.entry("spotifai", List.of("spotify", "Spotify")),
            Map.entry("spotifi", List.of("spotify", "Spotify")),
            Map.entry("whatsapp", List.of("WhatsApp")),
            Map.entry("wa", List.of("WhatsApp")),
            Map.entry("wasap", List.of("WhatsApp")),
            Map.entry("watsap", List.of("WhatsApp")),
            Map.entry("discord", List.of("discord", "Discord")),
            Map.entry("diskord", List.of("discord", "Discord")),
            Map.entry("intellij", List.of("idea", "intellij-idea-ultimate", "intellij-idea-community", "IntelliJ IDEA")),
            Map.entry("intellij idea", List.of("idea", "intellij-idea-ultimate", "IntelliJ IDEA")),
            Map.entry("vscode", List.of("code", "Visual Studio Code")),
            Map.entry("vs code", List.of("code", "Visual Studio Code")),
            Map.entry("vskod", List.of("code", "Visual Studio Code")),
            Map.entry("visual studio code", List.of("code", "Visual Studio Code")),
            Map.entry("terminal", List.of("x-terminal-emulator", "gnome-terminal", "konsole", "Terminal", "wt.exe"))
    );

    private final OSAdapterRegistry adapterRegistry;
    private final SettingsDao settingsDao;
    private final ProjectTaskDao projectDao;
    private final PermissionManager permissionManager;

    public ApplicationLauncher(OSAdapterRegistry adapterRegistry,
                               SettingsDao settingsDao,
                               ProjectTaskDao projectDao,
                               PermissionManager permissionManager) {
        this.adapterRegistry = adapterRegistry;
        this.settingsDao = settingsDao;
        this.projectDao = projectDao;
        this.permissionManager = permissionManager;
    }

    public CommandOutcome launchApplication(long userId, String requestedName, String actor) {
        if (requestedName == null || requestedName.isBlank()) {
            return new CommandOutcome(false, 1, "", "Application name is empty");
        }
        var decision = permissionManager.authorize(
                "open_application",
                "Launch application '" + requestedName + "'",
                "{\"app\":\"" + requestedName + "\"}",
                actor
        );
        if (!decision.permitted()) {
            return new CommandOutcome(false, 1, "", decision.reason());
        }

        // 1. Check user-configured application_registry in PostgreSQL
        Optional<RegisteredApp> registered = findRegisteredApp(userId, requestedName);
        if (registered.isPresent()) {
            RegisteredApp app = registered.get();
            String expandedPath = OSDetector.expandUserPath(app.executablePath());
            List<String> args = (app.arguments() == null || app.arguments().isBlank())
                    ? List.of()
                    : Arrays.asList(app.arguments().trim().split("\\s+"));
            return adapterRegistry.current().openApplication(expandedPath, args);
        }

        // 2. Try platform-known binary candidates
        String cleanedName = requestedName.trim().replaceAll("[.!?]+$", "").trim();
        String key = cleanedName.toLowerCase(Locale.ROOT);
        List<String> candidates = PLATFORM_COMMON_BINARIES.getOrDefault(key, List.of(cleanedName));
        CommandOutcome lastOutcome = null;
        for (String candidate : candidates) {
            lastOutcome = adapterRegistry.current().openApplication(candidate, List.of());
            if (lastOutcome.success()) {
                return new CommandOutcome(true, 0, "Verified launch of '" + candidate + "' (" + lastOutcome.stdout().trim() + ")", "");
            }
        }

        return new CommandOutcome(
                false,
                lastOutcome != null ? lastOutcome.exitCode() : -1,
                "",
                "Application '" + requestedName + "' is not installed or registered on this system. You can register its executable path in System Control -> Application Registry."
        );
    }

    public CommandOutcome openUrl(String url, String preferredBrowser, String actor) {
        if (url == null || url.isBlank()) {
            return new CommandOutcome(false, 1, "", "URL is empty");
        }
        String cleanUrl = url.trim();
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            cleanUrl = "https://" + cleanUrl;
        }
        var decision = permissionManager.authorize(
                "open_application",
                "Open URL '" + cleanUrl + "'",
                "{\"url\":\"" + cleanUrl + "\"}",
                actor
        );
        if (!decision.permitted()) {
            return new CommandOutcome(false, 1, "", decision.reason());
        }
        if (preferredBrowser != null && !preferredBrowser.isBlank() && OSDetector.isMac()) {
            CommandOutcome macBrowser = ProcessRunner.run(List.of("open", "-a", preferredBrowser, cleanUrl), 8);
            if (macBrowser.success()) {
                return new CommandOutcome(true, 0, "Opened " + cleanUrl + " in " + preferredBrowser, "");
            }
        }
        CommandOutcome out = adapterRegistry.current().openPathOrUrl(cleanUrl);
        if (out.success()) {
            return new CommandOutcome(true, 0, "Opened " + cleanUrl, "");
        }
        return out;
    }

    /**
     * Sends a WhatsApp message by contact name or phone number via WhatsApp Desktop (macOS) after mandatory
     * HIGH-risk operator confirmation. Never claims success if macOS Accessibility permission or WhatsApp fails.
     */
    public CommandOutcome sendWhatsAppMessage(String recipient, String message, String actor) {
        if (recipient == null || recipient.isBlank() || message == null || message.isBlank()) {
            return new CommandOutcome(false, 1, "", "Recipient contact name/number and message text are both required.");
        }
        String cleanRecipient = recipient.trim();
        String cleanMessage = message.trim();

        var decision = permissionManager.authorize(
                "send_whatsapp",
                "Send WhatsApp message to '" + cleanRecipient + "'",
                "{\"recipient\":\"" + cleanRecipient.replace("\"", "'")
                        + "\",\"message\":\"" + cleanMessage.replace("\"", "'") + "\"}",
                actor
        );
        if (!decision.permitted()) {
            return new CommandOutcome(false, 1, "", "WhatsApp send cancelled/denied: " + decision.reason());
        }

        if (!OSDetector.isMac()) {
            return new CommandOutcome(false, 1, "",
                    "Contact-name WhatsApp Desktop automation is currently implemented for macOS WhatsApp Desktop.");
        }

        // Check if recipient is a phone number (e.g. 0812..., +62812..., 62812...)
        String digitsOnly = cleanRecipient.replaceAll("[\\s\\-()+]", "");
        boolean isPhone = digitsOnly.matches("\\d{8,15}");
        if (!isPhone) {
            // Try resolving contact name -> phone number from macOS Contacts.app first (exact & reliable)
            String lookedUpPhone = lookupMacContactPhone(cleanRecipient);
            if (lookedUpPhone != null) {
                digitsOnly = lookedUpPhone;
                isPhone = true;
            }
        }
        if (isPhone) {
            if (digitsOnly.startsWith("0")) {
                digitsOnly = "62" + digitsOnly.substring(1);
            }
            String encodedMsg = java.net.URLEncoder.encode(cleanMessage, java.nio.charset.StandardCharsets.UTF_8)
                    .replace("+", "%20");
            String waUri = "whatsapp://send?phone=" + digitsOnly + "&text=" + encodedMsg;
            CommandOutcome openRes = ProcessRunner.run(List.of("open", waUri), 8);
            if (!openRes.success()) {
                return new CommandOutcome(false, openRes.exitCode(), "", "Failed to open WhatsApp URI: " + openRes.stderr());
            }
            String sendScript = """
                    delay 2.0
                    tell application "WhatsApp" to activate
                    delay 0.5
                    tell application "System Events"
                        tell process "WhatsApp"
                            key code 36
                        end tell
                    end tell
                    """;
            CommandOutcome sendRes = ProcessRunner.run(List.of("osascript", "-e", sendScript), 12);
            if (!sendRes.success()) {
                return new CommandOutcome(false, sendRes.exitCode(), "", formatMacAccessibilityError(sendRes.stderr()));
            }
            return new CommandOutcome(true, 0,
                    "Pesan WhatsApp dikirim ke " + cleanRecipient + " (" + digitsOnly + "): \"" + cleanMessage + "\"", "");
        }

        // Fallback for WhatsApp-only contacts: Cmd+F search -> real CoreGraphics HID click on top result -> real click on composer -> paste & Enter
        if (!copyToMacClipboard(cleanRecipient)) {
            return new CommandOutcome(false, 1, "", "Failed to copy contact name to macOS clipboard via pbcopy.");
        }
        String searchScript = """
                tell application "WhatsApp" to activate
                delay 0.7
                tell application "System Events"
                    tell process "WhatsApp"
                        keystroke "f" using command down
                        delay 0.45
                        keystroke "a" using command down
                        keystroke "v" using command down
                        delay 1.3
                        set winPos to position of window 1
                        set winSize to size of window 1
                        return (item 1 of winPos as text) & "," & (item 2 of winPos as text) & "," & (item 1 of winSize as text) & "," & (item 2 of winSize as text)
                    end tell
                end tell
                """;
        CommandOutcome step1 = ProcessRunner.run(List.of("osascript", "-e", searchScript), 15);
        if (!step1.success()) {
            return new CommandOutcome(false, step1.exitCode(), "", formatMacAccessibilityError(step1.stderr()));
        }

        int[] bounds = parseMacWindowBounds(step1.stdout());
        if (bounds == null) {
            return new CommandOutcome(false, 1, "", "Could not read WhatsApp window coordinates.");
        }
        int wx = bounds[0], wy = bounds[1], ww = bounds[2], wh = bounds[3];

        // Real HID mouse click on the top search result row in the Chats sidebar
        if (!realMacClick(wx + 175, wy + 150)) {
            return new CommandOutcome(false, 1, "", formatMacAccessibilityError("CoreGraphics click failed"));
        }
        sleepQuiet(700);

        if (!copyToMacClipboard(cleanMessage)) {
            return new CommandOutcome(false, 1, "", "Opened chat for '" + cleanRecipient + "' but failed to copy message to clipboard.");
        }

        // Real HID mouse click directly inside the bottom message input box
        if (!realMacClick(wx + (int) (ww * 0.65), wy + wh - 32)) {
            return new CommandOutcome(false, 1, "", formatMacAccessibilityError("CoreGraphics composer click failed"));
        }
        sleepQuiet(350);

        String pasteAndSend = """
                tell application "WhatsApp" to activate
                delay 0.2
                tell application "System Events"
                    tell process "WhatsApp"
                        keystroke "v" using command down
                        delay 0.4
                        key code 36
                    end tell
                end tell
                """;
        CommandOutcome step2 = ProcessRunner.run(List.of("osascript", "-e", pasteAndSend), 12);
        if (!step2.success()) {
            return new CommandOutcome(false, step2.exitCode(), "", formatMacAccessibilityError(step2.stderr()));
        }

        return new CommandOutcome(true, 0,
                "Pesan WhatsApp dikirim ke kontak '" + cleanRecipient + "': \"" + cleanMessage + "\"", "");
    }

    private int[] parseMacWindowBounds(String raw) {
        if (raw == null) {
            return null;
        }
        String[] parts = raw.trim().split(",");
        if (parts.length != 4) {
            return null;
        }
        try {
            return new int[]{
                    (int) Double.parseDouble(parts[0].trim()),
                    (int) Double.parseDouble(parts[1].trim()),
                    (int) Double.parseDouble(parts[2].trim()),
                    (int) Double.parseDouble(parts[3].trim())
            };
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private boolean realMacClick(int x, int y) {
        String jxa = "ObjC.import('CoreGraphics');"
                + "var pt = $.CGPointMake(" + x + ", " + y + ");"
                + "var mv = $.CGEventCreateMouseEvent(null, $.kCGEventMouseMoved, pt, $.kCGMouseButtonLeft);"
                + "$.CGEventPost($.kCGHIDEventTap, mv);"
                + "delay(0.06);"
                + "var dn = $.CGEventCreateMouseEvent(null, $.kCGEventLeftMouseDown, pt, $.kCGMouseButtonLeft);"
                + "var up = $.CGEventCreateMouseEvent(null, $.kCGEventLeftMouseUp, pt, $.kCGMouseButtonLeft);"
                + "$.CGEventPost($.kCGHIDEventTap, dn);"
                + "delay(0.08);"
                + "$.CGEventPost($.kCGHIDEventTap, up);";
        return ProcessRunner.run(List.of("osascript", "-l", "JavaScript", "-e", jxa), 6).success();
    }

    private void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String lookupMacContactPhone(String contactName) {
        String safe = contactName.replace("\\", "").replace("\"", "");
        String script = "tell application \"Contacts\"\n"
                + "  set matches to every person whose name contains \"" + safe + "\"\n"
                + "  if (count of matches) > 0 then\n"
                + "    set p to item 1 of matches\n"
                + "    if (count of phones of p) > 0 then\n"
                + "      return value of phone 1 of p\n"
                + "    end if\n"
                + "  end if\n"
                + "end tell";
        CommandOutcome res = ProcessRunner.run(List.of("osascript", "-e", script), 5);
        if (res.success() && res.stdout() != null) {
            String digits = res.stdout().replaceAll("[^0-9]", "");
            if (digits.length() >= 8 && digits.length() <= 15) {
                return digits;
            }
        }
        return null;
    }

    private boolean copyToMacClipboard(String text) {
        try {
            Process p = new ProcessBuilder("pbcopy").start();
            try (java.io.OutputStream os = p.getOutputStream()) {
                os.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private String formatMacAccessibilityError(String stderr) {
        String err = stderr == null ? "" : stderr.trim();
        if (err.contains("1002") || err.contains("1719") || err.toLowerCase(Locale.ROOT).contains("assistive")) {
            return "macOS memblokir kontrol keyboard otomatis. Aktifkan izin di: "
                    + "System Settings -> Privacy & Security -> Accessibility -> centang Terminal (lalu coba lagi). Detail: " + err;
        }
        return "Gagal mengirim pesan WhatsApp via macOS automation: " + err;
    }

    public CommandOutcome openProject(long userId, String projectName, String actor) {
        var decision = permissionManager.authorize(
                "open_application",
                "Open project '" + projectName + "'",
                "{\"project\":\"" + projectName + "\"}",
                actor
        );
        if (!decision.permitted()) {
            return new CommandOutcome(false, 1, "", decision.reason());
        }
        if (projectDao != null) {
            try {
                Optional<Project> projOpt = projectDao.findProjectByName(userId, projectName);
                if (projOpt.isPresent()) {
                    Project proj = projOpt.get();
                    Path root = Path.of(OSDetector.expandUserPath(proj.rootPath()));
                    if (!Files.exists(root)) {
                        return new CommandOutcome(false, 1, "", "Registered project path does not exist: " + root);
                    }
                    if (proj.ideCommand() != null && !proj.ideCommand().isBlank()) {
                        return adapterRegistry.current().openApplication(proj.ideCommand(), List.of(root.toString()));
                    }
                    return adapterRegistry.current().openPathOrUrl(root.toString());
                }
            } catch (SQLException ignored) {
            }
        }
        return new CommandOutcome(false, 1, "", "Project '" + projectName + "' is not registered yet.");
    }

    public CommandOutcome openStandardFolder(String folderKeyword, String actor) {
        String home = System.getProperty("user.home", ".");
        Path target = switch (folderKeyword.toLowerCase(Locale.ROOT)) {
            case "downloads", "download", "unduhan" -> Path.of(home, "Downloads");
            case "documents", "dokumen" -> Path.of(home, "Documents");
            case "desktop" -> Path.of(home, "Desktop");
            default -> Path.of(OSDetector.expandUserPath(folderKeyword));
        };
        var decision = permissionManager.authorize(
                "open_application",
                "Open folder " + target,
                "{\"folder\":\"" + target + "\"}",
                actor
        );
        if (!decision.permitted()) {
            return new CommandOutcome(false, 1, "", decision.reason());
        }
        if (!Files.exists(target)) {
            return new CommandOutcome(false, 1, "", "Directory does not exist on disk: " + target);
        }
        CommandOutcome opened = adapterRegistry.current().openPathOrUrl(target.toString());
        if (opened.success()) {
            return new CommandOutcome(true, 0, "Opened folder: " + target, "");
        }
        return new CommandOutcome(false, opened.exitCode(), "", "Verified folder exists at " + target + ", but desktop file manager could not open in current display session: " + opened.stderr());
    }

    private Optional<RegisteredApp> findRegisteredApp(long userId, String query) {
        if (settingsDao == null) {
            return Optional.empty();
        }
        try {
            String q = query.trim().toLowerCase(Locale.ROOT);
            String currentOs = OSDetector.current().name();
            return settingsDao.listApplications(userId).stream()
                    .filter(a -> "ALL".equalsIgnoreCase(a.osPlatform()) || currentOs.equalsIgnoreCase(a.osPlatform()))
                    .filter(a -> a.appName().toLowerCase(Locale.ROOT).equals(q)
                            || (a.aliasKeywords() != null && a.aliasKeywords().toLowerCase(Locale.ROOT).contains(q)))
                    .findFirst();
        } catch (SQLException e) {
            return Optional.empty();
        }
    }
}
