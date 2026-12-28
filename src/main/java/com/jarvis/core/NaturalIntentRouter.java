package com.jarvis.core;

import com.jarvis.ai.AIProviderRegistry;
import com.jarvis.automation.AutomationEngine;
import com.jarvis.computer.FileManagementService.FileMetadata;
import com.jarvis.computer.OSAdapter.CommandOutcome;
import com.jarvis.computer.SystemControlService;
import com.jarvis.computer.vision.ScreenCaptureService;
import com.jarvis.computer.vision.VisualAnalysisService;
import com.jarvis.dao.ProjectTaskDao;
import com.jarvis.intelligence.IntelligenceAdapters.SearchReport;
import com.jarvis.intelligence.IntelligenceAdapters.SearchSnippet;
import com.jarvis.intelligence.IntelligenceAdapters.WeatherReport;
import com.jarvis.intelligence.IntelligenceService;
import com.jarvis.memory.MemoryService;
import com.jarvis.model.AIMode;
import com.jarvis.model.MemoryItem;
import com.jarvis.model.Project;
import com.jarvis.model.Reminder;
import com.jarvis.model.Workflow;
import com.jarvis.model.Workflow.WorkflowExecution;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic bilingual (English & Indonesian) command & intent processor.
 * Executes verified system actions, workflows, memory persistence, screen analysis, reminders,
 * and AI mode switches directly so J.A.R.V.I.S remains reliable even when offline.
 */
public class NaturalIntentRouter {

    private static final Pattern VOLUME_PATTERN = Pattern.compile("(?i)(?:set\\s+volume\\s+(?:to\\s+)?|atur\\s+volume\\s+(?:ke\\s+)?)(\\d{1,3})\\s*(?:%|percent|persen)?");
    private static final Pattern FILE_SEARCH_PATTERN = Pattern.compile("(?i)(?:search\\s+for\\s+(?:a\\s+)?file\\s+(?:named|called)\\s+|cari\\s+file\\s+(?:bernama\\s+)?)([\\w.\\-]+)");
    private static final Pattern OPEN_PROJECT_PATTERN = Pattern.compile("(?i)(?:open\\s+(?:my\\s+)?|buka\\s+proyek\\s+)([a-zA-Z0-9_\\-]+)\\s+project");
    private static final Pattern OPEN_APP_PATTERN = Pattern.compile("(?i)^(?:hey\\s+jarvis[,\\s]+|jarvis[,\\s]+)?(?:please\\s+|tolong\\s+)?(?:open|launch|buka|jalankan)\\s+(.+)$");
    private static final Pattern COMPOUND_PROMPT_PATTERN = Pattern.compile("(?i)\\b(?:terus|trus|lalu|kemudian|sambil|dan|then|and|also|cek|check|lihat|cari|apakah|tanya|bilang)\\b|\\?");
    private static final Pattern GARBLED_NON_APP_WORDS = Pattern.compile("(?i)\\b(?:yang|itu|ini|tidak|terlalu|akun|kenapa|gimana|bagaimana|apa|untuk|dengan|dari|atau|kalau|kalo)\\b");
    private static final Pattern WEB_SEARCH_PATTERN = Pattern.compile("(?i)(?:search\\s+the\\s+web\\s+for|search\\s+for|cari\\s+di\\s+web\\s+tentang|cari\\s+informasi)\\s+(.+)");
    private static final Pattern WEATHER_PATTERN = Pattern.compile("(?i)(?:weather\\s+in|what(?:'s|\\s+is)\\s+the\\s+weather(?:\\s+in)?|cuaca\\s+di)\\s*([a-zA-Z\\s]*)");
    private static final Pattern RECORD_DURATION_PATTERN = Pattern.compile("(?i)(\\d{1,4})\\s*(?:detik|second|seconds|sec|s)\\b");

    public record DirectIntentOutcome(boolean handled, String toolName, boolean toolSuccess, String responseText) {
    }

    private final long userId;
    private final AIProviderRegistry aiRegistry;
    private final SystemControlService systemControl;
    private final ScreenCaptureService screenCapture;
    private final VisualAnalysisService visualAnalysis;
    private final AutomationEngine automationEngine;
    private final MemoryService memoryService;
    private final IntelligenceService intelligenceService;
    private final ProjectTaskDao projectTaskDao;

    public NaturalIntentRouter(long userId,
                               AIProviderRegistry aiRegistry,
                               SystemControlService systemControl,
                               ScreenCaptureService screenCapture,
                               VisualAnalysisService visualAnalysis,
                               AutomationEngine automationEngine,
                               MemoryService memoryService,
                               IntelligenceService intelligenceService,
                               ProjectTaskDao projectTaskDao) {
        this.userId = userId;
        this.aiRegistry = aiRegistry;
        this.systemControl = systemControl;
        this.screenCapture = screenCapture;
        this.visualAnalysis = visualAnalysis;
        this.automationEngine = automationEngine;
        this.memoryService = memoryService;
        this.intelligenceService = intelligenceService;
        this.projectTaskDao = projectTaskDao;
    }

    public DirectIntentOutcome tryHandleDirectIntent(String rawInput) {
        if (rawInput == null || rawInput.isBlank()) {
            return new DirectIntentOutcome(false, null, false, "");
        }
        String cleaned = stripWakePrefix(rawInput.trim());
        String lower = cleaned.toLowerCase(Locale.ROOT);

        // 1. AI Mode switching
        if (lower.contains("switch to ollama cloud") || lower.contains("use ollama cloud")) {
            aiRegistry.setActiveCloudProviderId("ollama-cloud");
            aiRegistry.setCurrentMode(AIMode.CLOUD);
            return new DirectIntentOutcome(true, "ai_mode_switch", true,
                    "Switched to CLOUD AI mode targeting Ollama Cloud (" + aiRegistry.activeProviderSummary() + ").");
        }
        if (lower.contains("switch to local ai") || lower.contains("mode lokal") || lower.equals("local mode")) {
            aiRegistry.setCurrentMode(AIMode.LOCAL);
            return new DirectIntentOutcome(true, "ai_mode_switch", true,
                    "Switched to LOCAL AI mode. All inference requests will stay strictly on your local Ollama runtime.");
        }
        if (lower.contains("switch to cloud ai") || lower.contains("mode cloud")) {
            aiRegistry.setCurrentMode(AIMode.CLOUD);
            return new DirectIntentOutcome(true, "ai_mode_switch", true,
                    "Switched to CLOUD AI mode (" + aiRegistry.activeProviderSummary() + ").");
        }
        if (lower.contains("switch to hybrid") || lower.contains("mode hybrid")) {
            aiRegistry.setCurrentMode(AIMode.HYBRID);
            return new DirectIntentOutcome(true, "ai_mode_switch", true,
                    "Switched to HYBRID AI routing mode.");
        }

        // 2. Explicit memory storage ("Remember that...", "Ingat bahwa...")
        Optional<MemoryItem> savedMem = memoryService.tryExtractAndSave(userId, rawInput);
        if (savedMem.isPresent()) {
            MemoryItem m = savedMem.get();
            return new DirectIntentOutcome(true, "memory_store", true,
                    "Understood. Stored in Personal Memory under [" + m.category().displayName() + "]: \"" + m.content() + "\".");
        }

        // 3. Automation Workflow matching ("prepare my development environment", "prepare my workspace")
        if (lower.contains("prepare my development environment") || lower.contains("prepare my workspace")
                || lower.contains("siapkan lingkungan pengembangan")) {
            Optional<Workflow> wf = automationEngine.workflows().findMatchingWorkflow(userId, "Prepare Development Environment");
            if (wf.isPresent()) {
                WorkflowExecution exec = automationEngine.runWorkflow(wf.get(), "VOICE_OR_CHAT");
                boolean ok = "COMPLETED".equals(exec.status());
                return new DirectIntentOutcome(true, "execute_workflow", ok,
                        "Workflow '" + wf.get().name() + "' finished with status " + exec.status()
                                + " (" + exec.stepsCompleted() + "/" + exec.totalSteps() + " steps verified).\n\n" + exec.executionLog());
            }
        }
        Optional<Workflow> customWf = automationEngine.workflows().findMatchingWorkflow(userId, cleaned);
        if (customWf.isPresent() && (lower.startsWith("run workflow") || lower.startsWith("execute workflow") || lower.equals(customWf.get().triggerPhrase()))) {
            WorkflowExecution exec = automationEngine.runWorkflow(customWf.get(), "VOICE_OR_CHAT");
            return new DirectIntentOutcome(true, "execute_workflow", "COMPLETED".equals(exec.status()),
                    "Workflow '" + customWf.get().name() + "' status: " + exec.status() + "\n" + exec.executionLog());
        }

        // 4. Volume control ("Set volume to 40 percent")
        Matcher volMatcher = VOLUME_PATTERN.matcher(cleaned);
        if (volMatcher.find()) {
            int pct = Integer.parseInt(volMatcher.group(1));
            CommandOutcome out = systemControl.volume().setVolume(pct, "OPERATOR");
            return new DirectIntentOutcome(true, "set_volume", out.success(), out.summary());
        }

        // 5. CPU / System telemetry ("What's my CPU usage?", "Show me the current system information")
        if (lower.contains("cpu usage") || lower.contains("system information") || lower.contains("ram usage")
                || lower.contains("penggunaan cpu") || lower.contains("informasi sistem")) {
            var telemetry = systemControl.systemInfo().captureTelemetry();
            return new DirectIntentOutcome(true, "system_info", true, telemetry.formattedSummary());
        }

        // 6. Screen capture, Screen recording & Visual analysis
        if (lower.contains("stop record") || lower.contains("stop rekaman") || lower.contains("hentikan rekaman")
                || lower.contains("berhenti rekam") || lower.contains("stop screen recording")) {
            var rec = screenCapture.stopScreenRecording();
            return new DirectIntentOutcome(true, "record_screen", rec.success(), rec.message());
        }
        if (lower.contains("record layar") || lower.contains("rekam layar") || lower.contains("screen record")
                || lower.contains("record screen") || lower.contains("rekaman layar")) {
            int duration = 0;
            Matcher dm = RECORD_DURATION_PATTERN.matcher(cleaned);
            if (dm.find()) {
                duration = Integer.parseInt(dm.group(1));
            }
            var rec = screenCapture.startScreenRecording(duration, "OPERATOR");
            return new DirectIntentOutcome(true, "record_screen", rec.success(), rec.message());
        }
        if (lower.contains("analyze my screen") || lower.contains("kenapa error ini") || lower.contains("analisis layar")) {
            String analysis = visualAnalysis.analyzeLiveScreen(cleaned, false, "OPERATOR");
            return new DirectIntentOutcome(true, "capture_screen", !analysis.startsWith("Unable to analyze"), analysis);
        }
        if (lower.contains("screenshot") || lower.contains("tangkapan layar") || lower.contains("tangkap layar")
                || lower.contains("ss layar")) {
            var cap = screenCapture.captureFullScreen(true, "OPERATOR");
            String msg = cap.success()
                    ? "Screenshot berhasil diambil dan disimpan di " + cap.imagePath() + " (" + cap.width() + "x" + cap.height() + ")."
                    : "Screenshot gagal: " + cap.message();
            return new DirectIntentOutcome(true, "capture_screen", cap.success(), msg);
        }

        // 7. Sleep / Lock workstation & Close active application
        if (lower.equals("sleep") || lower.contains("sleep laptop") || lower.contains("sleep mac")
                || lower.contains("sleep komputer") || lower.contains("tidurkan") || lower.contains("mode tidur")
                || lower.contains("lock my computer") || lower.contains("lock workstation")
                || lower.contains("lock screen") || lower.contains("kunci komputer") || lower.contains("kunci layar")) {
            CommandOutcome out = systemControl.windows().lockWorkstation("OPERATOR");
            return new DirectIntentOutcome(true, "lock_workstation", out.success(), out.summary());
        }
        if (lower.equals("close the active application") || lower.equals("close active window") || lower.equals("tutup aplikasi aktif")) {
            CommandOutcome out = systemControl.windows().closeActiveApplication("OPERATOR");
            return new DirectIntentOutcome(true, "close_application", out.success(), out.summary());
        }

        // 8. File search ("Search for a file named report.pdf")
        Matcher fileSearch = FILE_SEARCH_PATTERN.matcher(cleaned);
        if (fileSearch.find()) {
            String fileName = fileSearch.group(1);
            Path home = Path.of(System.getProperty("user.home", "."));
            List<FileMetadata> matches = systemControl.files().searchFiles(home, fileName, 4, 15, "OPERATOR");
            if (matches.isEmpty()) {
                return new DirectIntentOutcome(true, "search_files", true,
                        "Searched " + home + " (depth 4): no files matching '" + fileName + "' were found.");
            }
            StringBuilder sb = new StringBuilder("Found ").append(matches.size()).append(" matching file(s):\n");
            for (FileMetadata fm : matches) {
                sb.append("• ").append(fm.path()).append(" (").append(fm.sizeBytes()).append(" bytes)\n");
            }
            return new DirectIntentOutcome(true, "search_files", true, sb.toString().trim());
        }

        // 9. Summarize current projects
        if (lower.contains("summarize my current projects") || lower.contains("ringkas proyek saya")) {
            return new DirectIntentOutcome(true, "list_projects", true, summarizeProjects());
        }

        // 10. Create reminder ("create a reminder for tomorrow...")
        if (lower.startsWith("create a reminder") || lower.startsWith("remind me") || lower.startsWith("buat pengingat")) {
            OffsetDateTime due = lower.contains("tomorrow") || lower.contains("besok")
                    ? OffsetDateTime.now().plusDays(1)
                    : OffsetDateTime.now().plusHours(1);
            Reminder r = intelligenceService.createReminder(userId, cleaned, "Created via JARVIS assistant", due, "NONE");
            return new DirectIntentOutcome(true, "manage_reminder", true,
                    "Reminder scheduled (#" + r.id() + "): \"" + r.title() + "\" for " + r.remindAt() + ".");
        }

        // 11. Web search & Weather
        Matcher webMatcher = WEB_SEARCH_PATTERN.matcher(cleaned);
        if (webMatcher.find()) {
            String q = webMatcher.group(1).trim();
            SearchReport report = intelligenceService.searchWeb(q);
            if (!report.available()) {
                return new DirectIntentOutcome(true, "web_intelligence", false, report.statusNote());
            }
            if (report.results().isEmpty()) {
                return new DirectIntentOutcome(true, "web_intelligence", true, report.statusNote());
            }
            StringBuilder sb = new StringBuilder("Web Intelligence Results for '").append(q).append("':\n");
            for (SearchSnippet s : report.results()) {
                sb.append("• [").append(s.source()).append(" @ ").append(s.retrievedAt()).append("] ")
                        .append(s.title()).append(" — ").append(s.summary());
                if (!s.url().isBlank()) {
                    sb.append(" (").append(s.url()).append(")");
                }
                sb.append("\n");
            }
            return new DirectIntentOutcome(true, "web_intelligence", true, sb.toString().trim());
        }

        Matcher wxMatcher = WEATHER_PATTERN.matcher(cleaned);
        if (wxMatcher.matches()) {
            String city = wxMatcher.group(1).trim();
            WeatherReport wx = intelligenceService.getWeather(city);
            if (!wx.available()) {
                return new DirectIntentOutcome(true, "web_intelligence", false, wx.statusNote());
            }
            return new DirectIntentOutcome(true, "web_intelligence", true,
                    String.format(Locale.ROOT, "Weather in %s: %.1f°C, %s, Wind %.1f km/h (Source: %s @ %s)",
                            wx.locationName(), wx.temperatureCelsius(), wx.conditionDescription(),
                            wx.windSpeedKmh(), wx.sourceName(), wx.retrievedAt()));
        }

        // 11b. Media playback ("play music", "pause", "next track", "buka spotify terus play music")
        Optional<DirectIntentOutcome> mediaOutcome = tryMediaIntent(cleaned, lower);
        if (mediaOutcome.isPresent()) {
            return mediaOutcome.get();
        }

        // 12. Open project / folder / application
        Matcher projMatcher = OPEN_PROJECT_PATTERN.matcher(cleaned);
        if (projMatcher.find()) {
            String projName = projMatcher.group(1);
            CommandOutcome out = systemControl.launcher().openProject(userId, projName, "OPERATOR");
            return new DirectIntentOutcome(true, "open_application", out.success(), out.summary());
        }

        if (lower.contains("open my downloads folder") || lower.contains("open downloads") || lower.contains("buka folder downloads")) {
            CommandOutcome out = systemControl.launcher().openStandardFolder("downloads", "OPERATOR");
            return new DirectIntentOutcome(true, "open_application", out.success(), out.summary());
        }

        Optional<DirectIntentOutcome> waOutcome = trySendWhatsAppIntent(cleaned);
        if (waOutcome.isPresent()) {
            return waOutcome.get();
        }

        Matcher openAppMatcher = OPEN_APP_PATTERN.matcher(cleaned);
        if (openAppMatcher.matches()) {
            String target = openAppMatcher.group(1).replaceAll("[.!?]+$", "").trim();
            if (target.toLowerCase(Locale.ROOT).endsWith(" folder")) {
                String folderName = target.substring(0, target.length() - " folder".length()).replace("my ", "").trim();
                CommandOutcome out = systemControl.launcher().openStandardFolder(folderName, "OPERATOR");
                return new DirectIntentOutcome(true, "open_application", out.success(), out.summary());
            }
            Optional<DirectIntentOutcome> webOutcome = tryOpenWebsiteIntent(target);
            if (webOutcome.isPresent()) {
                return webOutcome.get();
            }
            // Let multi-step, conversational, or garbled STT phrases fall through to LLM clarification / tool calling
            if (COMPOUND_PROMPT_PATTERN.matcher(target).find()
                    || GARBLED_NON_APP_WORDS.matcher(target).find()
                    || target.split("\\s+").length > 3) {
                return new DirectIntentOutcome(false, null, false, "");
            }
            CommandOutcome out = systemControl.launcher().launchApplication(userId, target, "OPERATOR");
            return new DirectIntentOutcome(true, "open_application", out.success(), out.summary());
        }

        return new DirectIntentOutcome(false, null, false, "");
    }

    private Optional<DirectIntentOutcome> tryMediaIntent(String cleaned, String lower) {
        boolean play = lower.matches(".*\\b(?:play|putar|nyalakan)\\s+(?:music|musik|lagu|laguku|song|musiknya|lagu ini)\\b.*")
                || lower.matches(".*\\b(?:buka|open)\\s+spotify\\s*(?:and|dan|terus|lalu)?\\s*(?:play|putar)?\\s*.*")
                && lower.matches(".*\\b(?:play|putar|music|musik|lagu)\\b.*");
        boolean pause = lower.matches(".*\\b(?:pause|jeda|hentikan|stop)\\s+(?:music|musik|lagu|lagunya|song|spotify)\\b.*");
        boolean next = lower.matches(".*\\b(?:(?:next|skip)\\s+(?:track|lagu|song|musik)|lagu\\s+berikutnya|musik\\s+berikutnya)\\b.*");
        boolean previous = lower.matches(".*\\b(?:previous|prev|lagu\\s+sebelumnya|kembali\\s+ke\\s+lagu\\s+sebelumnya)\\b.*");

        String action = play ? "PLAY" : pause ? "PAUSE" : next ? "NEXT" : previous ? "PREVIOUS" : null;
        if (action == null) {
            return Optional.empty();
        }
        if (play) {
            systemControl.launcher().launchApplication(userId, "Spotify", "OPERATOR");
        }
        CommandOutcome out = switch (action) {
            case "PLAY" -> systemControl.media().play();
            case "PAUSE" -> systemControl.media().pause();
            case "NEXT" -> systemControl.media().nextTrack();
            default -> systemControl.media().previousTrack();
        };
        String done = switch (action) {
            case "PLAY" -> "Playing music.";
            case "PAUSE" -> "Music paused.";
            case "NEXT" -> "Next track.";
            default -> "Previous track.";
        };
        return Optional.of(new DirectIntentOutcome(true, "media_control", out.success(),
                out.success() ? done : "Media control failed: " + out.summary()));
    }

    private Optional<DirectIntentOutcome> trySendWhatsAppIntent(String cleaned) {
        // Matches Indonesian & English patterns:
        // "pesan whatsapp ke nomor Aldo suruh ngecek ruangan B3 201"
        // "kirim whatsapp ke Aldo bilang halo"
        // "kirim pesan wa ke Aldo isi tolong cek"
        // "chat wa Aldo halo bro"
        // "send whatsapp to Aldo saying hello"
        Pattern waIndo = Pattern.compile(
                "(?i)^(?:tolong\\s+)?(?:(?:kirim(?:kan)?|kira(?:\\s+yang|\\s+mau\\s+ya)?|kiring)\\s+)?(?:pesan\\s+|chat\\s+)?(?:(?:whatsapp|wa)\\s+)?(?:ke[,:;.\\s]+)(?:nomor\\s+|kontak\\s+)?([a-zA-Z0-9_+\\-]+(?:\\s+(?-i:[A-Z])[a-zA-Z0-9_\\-]*)?)[.,:;!?]?\\s+(?:bilang|isi(?:nya)?|pesan(?:nya)?|kalau|kalo|bahwa|suruh|minta|tanya|kasih\\s+tahu|beritahu|:)?\\s*(.+)$"
        );
        Pattern waIndoShort = Pattern.compile(
                "(?i)^(?:tolong\\s+)?(?:(?:kirim(?:kan)?|kira|kiring)\\s+)?(?:pesan\\s+|chat\\s+)?(?:whatsapp|wa)[,:;.\\s]+(?:ke[,:;.\\s]+)?(?:nomor\\s+|kontak\\s+)?([a-zA-Z0-9_+\\-]+(?:\\s+(?-i:[A-Z])[a-zA-Z0-9_\\-]*)?)[.,:;!?]?\\s+(?:bilang|isi(?:nya)?|pesan(?:nya)?|kalau|kalo|bahwa|suruh|minta|tanya|kasih\\s+tahu|beritahu|:)?\\s*(.+)$"
        );
        Pattern waEn = Pattern.compile(
                "(?i)^(?:please\\s+)?(?:send\\s+(?:a\\s+)?)?(?:whatsapp|wa|message)(?:\\s+message)?\\s+(?:to[,:;.\\s]+)?([a-zA-Z0-9_+\\-]+(?:\\s+(?-i:[A-Z])[a-zA-Z0-9_\\-]*)?)[.,:;!?]?\\s+(?:saying|that|message|:)?\\s*(.+)$"
        );
        Matcher m = waIndo.matcher(cleaned);
        if (!m.matches()) {
            m = waIndoShort.matcher(cleaned);
        }
        if (!m.matches()) {
            m = waEn.matcher(cleaned);
        }
        if (!m.matches()) {
            return Optional.empty();
        }
        String recipient = m.group(1).replaceAll("^[,:;.!?\\s]+|[,:;.!?\\s]+$", "").trim();
        String msg = m.group(2).trim();
        // Keep "suruh ..." / "minta ..." / "tanya ..." inside the message when spoken naturally
        String fullLower = cleaned.toLowerCase(Locale.ROOT);
        for (String keepVerb : List.of("suruh ", "minta ", "tanya ", "tolong ")) {
            int idx = fullLower.indexOf(keepVerb);
            if (idx > 0 && cleaned.substring(idx).trim().endsWith(msg) && !msg.toLowerCase(Locale.ROOT).startsWith(keepVerb.trim())) {
                msg = cleaned.substring(idx).trim();
                break;
            }
        }
        if (recipient.isBlank() || msg.isBlank()) {
            return Optional.empty();
        }
        CommandOutcome out = systemControl.launcher().sendWhatsAppMessage(recipient, msg, "OPERATOR");
        return Optional.of(new DirectIntentOutcome(true, "send_whatsapp", out.success(), out.summary()));
    }

    private Optional<DirectIntentOutcome> tryOpenWebsiteIntent(String rawTarget) {
        String lower = rawTarget.toLowerCase(Locale.ROOT).trim();
        String browser = null;
        if (lower.contains("chrome")) {
            browser = "Google Chrome";
        } else if (lower.contains("safari")) {
            browser = "Safari";
        } else if (lower.contains("firefox")) {
            browser = "Firefox";
        }

        // Strip trailing/leading browser qualifier like "di chrome", "in chrome", "on chrome", "chrome"
        String sitePart = lower
                .replaceAll("\\b(?:di|in|on|via|pakai|ke)\\s+(?:google\\s+)?(?:chrome|safari|firefox)\\b", "")
                .replaceAll("\\b(?:google\\s+)?(?:chrome|safari|firefox)\\b", "")
                .replaceAll("\\s+", " ")
                .trim();

        // YouTube search e.g. "youtube cari lofi" / "youtube search lofi"
        if (sitePart.startsWith("youtube ") || sitePart.startsWith("yt ")) {
            String query = sitePart.replaceFirst("^(?:youtube|yt)\\s+(?:cari|search|play|putar)?\\s*", "").trim();
            if (!query.isBlank()) {
                String encoded = java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8);
                String url = "https://www.youtube.com/results?search_query=" + encoded;
                CommandOutcome out = systemControl.launcher().openUrl(url, browser != null ? browser : "Google Chrome", "OPERATOR");
                return Optional.of(new DirectIntentOutcome(true, "open_application", out.success(), out.summary()));
            }
        }

        String resolvedUrl = switch (sitePart) {
            case "youtube", "yt" -> "https://www.youtube.com";
            case "google" -> "https://www.google.com";
            case "gmail", "email" -> "https://mail.google.com";
            case "github" -> "https://github.com";
            case "chatgpt" -> "https://chatgpt.com";
            case "whatsapp web", "wa web" -> "https://web.whatsapp.com";
            case "instagram", "ig" -> "https://www.instagram.com";
            case "tiktok" -> "https://www.tiktok.com";
            case "netflix" -> "https://www.netflix.com";
            case "spotify web" -> "https://open.spotify.com";
            default -> {
                if (sitePart.startsWith("http://") || sitePart.startsWith("https://")
                        || sitePart.matches("^[a-z0-9\\-]+\\.(com|org|net|io|id|dev|ai|co\\.id)(/.*)?$")) {
                    yield sitePart;
                }
                yield null;
            }
        };

        if (resolvedUrl != null) {
            CommandOutcome out = systemControl.launcher().openUrl(resolvedUrl, browser, "OPERATOR");
            return Optional.of(new DirectIntentOutcome(true, "open_application", out.success(), out.summary()));
        }
        return Optional.empty();
    }

    private String summarizeProjects() {
        if (projectTaskDao != null) {
            try {
                List<Project> projects = projectTaskDao.listProjects(userId);
                if (!projects.isEmpty()) {
                    StringBuilder sb = new StringBuilder("Registered Operator Projects (" + projects.size() + "):\n");
                    for (Project p : projects) {
                        sb.append("• ").append(p.name()).append(" [").append(p.status()).append("] — ")
                                .append(p.rootPath());
                        if (p.description() != null && !p.description().isBlank()) {
                            sb.append(" (").append(p.description()).append(")");
                        }
                        sb.append("\n");
                    }
                    return sb.toString().trim();
                }
            } catch (SQLException ignored) {
            }
        }
        List<MemoryItem> projMemories = memoryService.searchMemories(userId, "project");
        if (!projMemories.isEmpty()) {
            StringBuilder sb = new StringBuilder("Projects found in Personal Memory:\n");
            for (MemoryItem m : projMemories) {
                sb.append("• ").append(m.memoryKey()).append(": ").append(m.content()).append("\n");
            }
            return sb.toString().trim();
        }
        return "No active projects are registered yet. You can add projects in PostgreSQL or tell me: 'Remember that my ORBIT project uses Java 21 and PostgreSQL.'";
    }

    private String stripWakePrefix(String text) {
        return com.jarvis.voice.VoiceEngineService.extractCommandAfterWake(text)
                .filter(s -> !s.isBlank())
                .orElseGet(() -> text.replaceFirst("(?i)^(?:(?:hey|hi|hello|halo|hai|ok|okay)\\s+)?jarvis[,:.!?\\s]+", "").trim());
    }
}
