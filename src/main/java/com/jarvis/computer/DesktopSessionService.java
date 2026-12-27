package com.jarvis.computer;

import com.jarvis.core.TaskCancellation;
import com.jarvis.security.PermissionManager;
import com.jarvis.security.RiskLevel;
import com.jarvis.util.JsonUtil;

import javax.imageio.ImageIO;
import java.awt.AWTException;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Robot;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Minimal desktop input session for the default display. Every action needs explicit HIGH approval
 * and a fresh observation; there is no autonomous loop here.
 */
public final class DesktopSessionService implements AutoCloseable {

    public record ImageBounds(int x, int y, int width, int height, double scale) {
        public boolean contains(int px, int py) {
            return px >= x && py >= y && px < x + width && py < y + height;
        }
    }

    public record Observation(String id, String displayId, ImageBounds bounds, long capturedAtEpochMillis,
                              String imageBase64, String activeWindowTitle) {
        public long capturedAt() {
            return capturedAtEpochMillis;
        }
    }

    record ActionPlan(String action, int x, int y, int amount, String text, String keyName, int keyCode) {
    }

    private static final String TOOL = "desktop_input";
    private static final String ACTOR = "DESKTOP_SESSION";
    private static final long OBSERVATION_TTL_MS = 60_000L;
    private static final long FOCUS_WAIT_MS = 5_000L;
    private static final int MAX_TEXT_LENGTH = 256;

    private static final Map<String, Integer> KEYS = Map.ofEntries(
            Map.entry("ENTER", KeyEvent.VK_ENTER),
            Map.entry("TAB", KeyEvent.VK_TAB),
            Map.entry("ESCAPE", KeyEvent.VK_ESCAPE),
            Map.entry("BACKSPACE", KeyEvent.VK_BACK_SPACE),
            Map.entry("DELETE", KeyEvent.VK_DELETE),
            Map.entry("LEFT", KeyEvent.VK_LEFT),
            Map.entry("RIGHT", KeyEvent.VK_RIGHT),
            Map.entry("UP", KeyEvent.VK_UP),
            Map.entry("DOWN", KeyEvent.VK_DOWN),
            Map.entry("HOME", KeyEvent.VK_HOME),
            Map.entry("END", KeyEvent.VK_END),
            Map.entry("PAGE_UP", KeyEvent.VK_PAGE_UP),
            Map.entry("PAGE_DOWN", KeyEvent.VK_PAGE_DOWN)
    );

    private final PermissionManager permissions;
    private final OSAdapterRegistry adapters;
    private final AtomicLong observationCounter = new AtomicLong();

    private volatile boolean active;
    private volatile boolean paused;
    private volatile long generation;
    private volatile Robot robot;
    private volatile Observation latest;
    private volatile long latestCapturedNanos;
    private volatile Point expectedPointer;
    private volatile Rectangle protectedRegion;
    private volatile ImageBounds displayBounds;
    private volatile String displayId = "display-0";
    private volatile String lastOutcome = "Desktop session has not started.";

    public DesktopSessionService(PermissionManager permissions) {
        this(permissions, null);
    }

    public DesktopSessionService(PermissionManager permissions, OSAdapterRegistry adapters) {
        if (permissions == null) {
            throw new IllegalArgumentException("PermissionManager is required");
        }
        this.permissions = permissions;
        this.adapters = adapters;
    }

    public synchronized String start() {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IllegalStateException("No graphical display is available; desktop input cannot start.");
        }
        if (isWayland()) {
            throw new IllegalStateException("Wayland blocks global input injection. Use an X11 session or a portal-based driver.");
        }
        if (active && robot != null) {
            return status();
        }
        GraphicsDevice device;
        Rectangle bounds;
        double scale;
        try {
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            device = env.getDefaultScreenDevice();
            if (device == null) {
                throw new IllegalStateException("No default screen device was found.");
            }
            GraphicsConfiguration config = device.getDefaultConfiguration();
            bounds = config.getBounds();
            scale = config.getDefaultTransform().getScaleX();
        } catch (RuntimeException e) {
            throw new IllegalStateException("Default display could not be resolved: " + e.getMessage(), e);
        }
        if (bounds.width <= 0 || bounds.height <= 0) {
            throw new IllegalStateException("Default display reports no usable bounds.");
        }
        Robot created;
        try {
            created = new Robot(device);
        } catch (AWTException | SecurityException e) {
            throw new IllegalStateException("Desktop input is unavailable: " + e.getMessage()
                    + (isMac() ? " Grant Accessibility permission to JARVIS in System Settings > Privacy & Security." : ""), e);
        }
        String id = device.getIDstring();
        this.displayId = id == null || id.isBlank() ? "display-0" : id;
        this.displayBounds = new ImageBounds(bounds.x, bounds.y, bounds.width, bounds.height, scale);
        this.robot = created;
        this.active = true;
        this.paused = false;
        this.latest = null;
        this.expectedPointer = null;
        this.generation++;
        String macNote = isMac()
                ? " macOS requires Screen Recording for snapshots and Accessibility for input; denial shows as unavailable or failed actions."
                : "";
        this.lastOutcome = "Desktop session ready.";
        return "Desktop session ready. Default display " + displayId + " " + bounds.width + "x" + bounds.height
                + " at (" + bounds.x + "," + bounds.y + "), scale " + scale
                + ". Default display only, other monitors are ignored. Each input asks for confirmation and needs a fresh observe()."
                + " Moving the pointer outside JARVIS cancels the next action. Stop ends screen access." + macNote;
    }

    public synchronized void stop() {
        generation++;
        active = false;
        paused = false;
        robot = null;
        latest = null;
        latestCapturedNanos = 0L;
        expectedPointer = null;
        lastOutcome = "Desktop session stopped. Completed actions are not undone.";
    }

    public synchronized void pause() {
        if (!active) {
            throw new IllegalStateException("Desktop session is not active.");
        }
        paused = true;
        latest = null;
        lastOutcome = "Desktop session paused. Resume then observe again.";
    }

    public synchronized void resume() {
        if (!active) {
            throw new IllegalStateException("Desktop session is not active.");
        }
        paused = false;
        latest = null;
        lastOutcome = "Desktop session resumed. Observe before the next action.";
    }

    public boolean isActive() {
        return active && robot != null;
    }

    public boolean isPaused() {
        return paused;
    }

    public void setProtectedRegion(Rectangle bounds) {
        protectedRegion = bounds == null || bounds.width <= 0 || bounds.height <= 0 ? null : new Rectangle(bounds);
    }

    public synchronized String status() {
        ImageBounds b = displayBounds;
        Rectangle panel = protectedRegion;
        Observation observation = latest;
        StringBuilder text = new StringBuilder("Desktop session: ")
                .append(isActive() ? (paused ? "paused" : "active") : "off")
                .append(". Display: ")
                .append(b == null ? "not resolved" : displayId + " " + b.width() + "x" + b.height()
                        + " at (" + b.x() + "," + b.y() + "), scale " + b.scale() + ", default display only")
                .append(". Protected panel: ")
                .append(panel == null ? "none" : panel.x + "," + panel.y + " " + panel.width + "x" + panel.height)
                .append(". Observation: ");
        if (observation == null) {
            text.append("none");
        } else {
            text.append(observation.id()).append(" for '").append(observation.activeWindowTitle())
                    .append("', age ").append(ageSeconds()).append("s");
        }
        return text.append(". Last: ").append(lastOutcome).toString();
    }

    public Observation observe() {
        Robot r;
        long sessionGeneration;
        ImageBounds bounds;
        String sessionDisplay;
        synchronized (this) {
            if (!active || robot == null) {
                throw new IllegalStateException("Desktop session is not active.");
            }
            if (paused) {
                throw new IllegalStateException("Desktop session is paused. Resume before observing.");
            }
            r = robot;
            sessionGeneration = generation;
            bounds = displayBounds;
            sessionDisplay = displayId;
        }
        TaskCancellation.check();
        BufferedImage image;
        try {
            image = r.createScreenCapture(new Rectangle(bounds.x(), bounds.y(), bounds.width(), bounds.height()));
        } catch (SecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Screen capture is unavailable: " + e.getMessage()
                    + (isMac() ? " Grant Screen Recording permission to JARVIS in System Settings > Privacy & Security." : ""), e);
        }
        if (image.getWidth() != bounds.width() || image.getHeight() != bounds.height()) {
            image = scaleToLogical(image, bounds.width(), bounds.height());
        }
        if (isMac() && isAllBlack(image)) {
            throw new IllegalStateException("Screen capture returned an all-black image. Screen Recording permission for JARVIS may be denied; grant it in System Settings > Privacy & Security > Screen Recording.");
        }
        String title = activeTitle();
        String id = "obs-" + observationCounter.incrementAndGet();
        String imageBase64 = encodePng(image);
        Observation observation = new Observation(id, sessionDisplay, bounds, System.currentTimeMillis(), imageBase64, title);
        synchronized (this) {
            if (!active || paused || generation != sessionGeneration) {
                throw new IllegalStateException("Desktop session changed during capture. Observe again.");
            }
            latest = observation;
            latestCapturedNanos = System.nanoTime();
            expectedPointer = pointer();
            lastOutcome = "Captured " + id + " for '" + (title.isBlank() ? "unknown window" : title) + "'.";
        }
        return observation;
    }

    public String perform(Map<String, Object> request) {
        if (request == null) {
            return blocked("No action request.");
        }
        String action = trimToNull(request.get("action"));
        if (action == null) {
            return blocked("Missing action.");
        }
        Robot r;
        long sessionGeneration;
        Observation observation;
        long capturedNanos;
        Point baseline;
        synchronized (this) {
            if (!active || robot == null) {
                return blocked("Desktop session is not active.");
            }
            if (paused) {
                return blocked("Desktop session is paused. Resume and observe again.");
            }
            r = robot;
            sessionGeneration = generation;
            observation = latest;
            capturedNanos = latestCapturedNanos;
            baseline = expectedPointer;
        }
        if (observation == null) {
            return blocked("No fresh observation. Call observe() before perform().");
        }
        String requestedObservation = trimToNull(request.get("observation_id"));
        if (!observation.id().equals(requestedObservation)) {
            return blocked("observation_id does not match the latest observation. Observe again.");
        }
        if ((System.nanoTime() - capturedNanos) / 1_000_000L > OBSERVATION_TTL_MS) {
            clearObservation(observation);
            return blocked("Observation is older than 60 seconds. Observe again.");
        }
        String titleAtObservation = observation.activeWindowTitle();
        if (titleAtObservation == null || titleAtObservation.isBlank() || "JARVIS".equalsIgnoreCase(titleAtObservation)
                || !reliableTitle(titleAtObservation)) {
            return blocked("Cannot verify the target window focus. Bring the target app forward and observe again.");
        }
        Point currentPointer = pointer();
        if (baseline != null && currentPointer != null && !baseline.equals(currentPointer)) {
            clearObservation(observation);
            return blocked("Pointer moved since the observation (user takeover). Observe again to continue.");
        }
        boolean pointerVerified = baseline != null && currentPointer != null;
        ActionPlan plan;
        try {
            plan = plan(request, observation.bounds(), protectedRegion);
        } catch (IllegalArgumentException e) {
            return blocked(e.getMessage());
        }
        String summary = describe(plan, observation.activeWindowTitle());
        String paramsJson = JsonUtil.toJson(actionParameters(plan, observation));
        PermissionManager.AuthorizationDecision decision;
        try {
            TaskCancellation.check();
            decision = permissions.authorize(TOOL, summary, paramsJson, ACTOR);
            TaskCancellation.check();
        } catch (CancellationException e) {
            return "CANCELLED: desktop action cancelled before approval.";
        }
        if (decision == null || !decision.permitted()) {
            lastOutcome = "Action not approved: " + summary;
            return blocked("Not approved: " + (decision == null ? "no authorization decision" : decision.reason()));
        }
        if (decision.riskLevel() != RiskLevel.HIGH) {
            return blocked("Desktop input requires HIGH-risk authorization; registry returned "
                    + decision.riskLevel() + ". Configure desktop_input as HIGH risk and observe again.");
        }

        boolean reliableFocus = adapters != null && reliableTitle(observation.activeWindowTitle());
        if (reliableFocus) {
            boolean regained;
            try {
                regained = waitForFocus(observation.activeWindowTitle(), FOCUS_WAIT_MS);
            } catch (CancellationException e) {
                return "CANCELLED: desktop action cancelled while waiting for the target window.";
            }
            if (!regained) {
                clearObservation(observation);
                return blocked("Original window '" + observation.activeWindowTitle()
                        + "' did not regain focus within 5 seconds. No input was sent. Observe again.");
            }
        } else {
            return blocked("Cannot verify the target window focus. Observe again with a readable active window title.");
        }

        Rectangle panel = protectedRegion;
        if (!observation.bounds().contains(plan.x(), plan.y()) && !plan.action().equals("type_text") && !plan.action().equals("key")) {
            return blocked("Target coordinates are outside the observed display.");
        }
        if (panel != null && (plan.action().equals("click") || plan.action().equals("scroll")) && panel.contains(plan.x(), plan.y())) {
            return blocked("Target coordinates are inside the protected JARVIS panel.");
        }

        String pointerNote = pointerVerified ? "" : " Pointer position could not be verified.";
        if (!reliableFocus) {
            pointerNote += " Focus could not be verified because no readable active window title is available.";
        }
        try {
            TaskCancellation.check();
            synchronized (this) {
                if (!active || paused || generation != sessionGeneration || latest != observation) {
                    return blocked("Desktop session changed before input was sent.");
                }
                TaskCancellation.check();
                execute(r, plan);
                latest = null;
                latestCapturedNanos = 0L;
                expectedPointer = pointer();
                lastOutcome = "Sent: " + summary + ".";
            }
        } catch (CancellationException e) {
            return "CANCELLED: desktop action cancelled before input was sent.";
        } catch (RuntimeException e) {
            return "FAILED: " + summary + " raised " + e.getMessage() + ".";
        }
        return "OK: " + summary + "." + pointerNote + " Observation consumed, observe again before the next action.";
    }

    @Override
    public void close() {
        stop();
    }

    public static ActionPlan plan(Map<String, Object> request, ImageBounds bounds, Rectangle panel) {
        String action = trimToNull(request.get("action"));
        if (action == null) {
            throw new IllegalArgumentException("Missing action.");
        }
        switch (action) {
            case "click" -> {
                int x = requireInt(request.get("x"), "x");
                int y = requireInt(request.get("y"), "y");
                requireOnDisplay(x, y, bounds);
                requireOutsidePanel(x, y, panel);
                return new ActionPlan("click", x, y, 0, null, null, 0);
            }
            case "scroll" -> {
                int x = requireInt(request.get("x"), "x");
                int y = requireInt(request.get("y"), "y");
                int amount = requireInt(request.get("amount"), "amount");
                if (amount == 0 || amount < -10 || amount > 10) {
                    throw new IllegalArgumentException("amount must be between -10 and 10 and not zero.");
                }
                requireOnDisplay(x, y, bounds);
                requireOutsidePanel(x, y, panel);
                return new ActionPlan("scroll", x, y, amount, null, null, 0);
            }
            case "type_text" -> {
                Object raw = request.get("text");
                if (!(raw instanceof String text)) {
                    throw new IllegalArgumentException("text must be a string.");
                }
                if (text.isEmpty() || text.length() > MAX_TEXT_LENGTH) {
                    throw new IllegalArgumentException("text must contain 1 to " + MAX_TEXT_LENGTH + " characters.");
                }
                for (int i = 0; i < text.length(); i++) {
                    char c = text.charAt(i);
                    if (c < 32 || c > 126) {
                        throw new IllegalArgumentException("text may only contain printable ASCII characters.");
                    }
                }
                return new ActionPlan("type_text", 0, 0, 0, text, null, 0);
            }
            case "key" -> {
                String key = trimToNull(request.get("key"));
                if (key == null) {
                    throw new IllegalArgumentException("key is required.");
                }
                String normalized = key.toUpperCase(Locale.ROOT);
                Integer code = KEYS.get(normalized);
                if (code == null) {
                    throw new IllegalArgumentException("key must be one of " + List.copyOf(KEYS.keySet()) + ".");
                }
                return new ActionPlan("key", 0, 0, 0, null, normalized, code);
            }
            default -> throw new IllegalArgumentException("action must be click, scroll, type_text, or key.");
        }
    }

    static String describe(ActionPlan plan, String title) {
        String window = title == null || title.isBlank() ? "the active window" : "'" + title + "'";
        return switch (plan.action()) {
            case "click" -> "Click left button at (" + plan.x() + "," + plan.y() + ") in " + window;
            case "scroll" -> "Scroll " + plan.amount() + " notches at (" + plan.x() + "," + plan.y() + ") in " + window;
            case "type_text" -> "Type " + plan.text().length() + " characters in " + window;
            case "key" -> "Press " + plan.keyName() + " in " + window;
            default -> "Desktop input in " + window;
        };
    }

    private static Map<String, Object> actionParameters(ActionPlan plan, Observation observation) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("action", plan.action());
        params.put("observation_id", observation.id());
        params.put("display_id", observation.displayId());
        params.put("active_window_title", observation.activeWindowTitle());
        switch (plan.action()) {
            case "click", "scroll" -> {
                params.put("x", plan.x());
                params.put("y", plan.y());
                if (plan.action().equals("scroll")) {
                    params.put("amount", plan.amount());
                }
            }
            case "type_text" -> params.put("text", plan.text());
            case "key" -> params.put("key", plan.keyName());
            default -> {
            }
        }
        return params;
    }

    private static void execute(Robot robot, ActionPlan plan) {
        switch (plan.action()) {
            case "click" -> {
                robot.mouseMove(plan.x(), plan.y());
                robot.delay(30);
                robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
                try {
                    robot.delay(30);
                } finally {
                    robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
                }
            }
            case "scroll" -> {
                robot.mouseMove(plan.x(), plan.y());
                robot.delay(20);
                robot.mouseWheel(plan.amount());
            }
            case "type_text" -> typeText(robot, plan.text());
            case "key" -> {
                robot.keyPress(plan.keyCode());
                try {
                    robot.delay(20);
                } finally {
                    robot.keyRelease(plan.keyCode());
                }
            }
            default -> throw new IllegalArgumentException("Unsupported action.");
        }
    }

    // ASCII typing assumes a US keyboard layout.
    private static void typeText(Robot robot, String text) {
        // macOS drops the first keystrokes right after focus changes; let the target settle.
        robot.delay(250);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int code = keyCodeFor(c);
            boolean shift = needsShift(c);
            if (shift) {
                robot.keyPress(KeyEvent.VK_SHIFT);
                robot.waitForIdle(); // Shift must reach the window server before the letter, or it types lowercase
            }
            try {
                robot.keyPress(code);
                try {
                    robot.delay(18);
                } finally {
                    robot.keyRelease(code);
                }
            } finally {
                if (shift) {
                    robot.waitForIdle();
                    robot.keyRelease(KeyEvent.VK_SHIFT);
                }
            }
        }
    }

    private static boolean needsShift(char c) {
        return switch (c) {
            case 'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'I', 'J', 'K', 'L', 'M', 'N', 'O', 'P', 'Q', 'R', 'S', 'T',
                 'U', 'V', 'W', 'X', 'Y', 'Z', '!', '"', '#', '$', '%', '&', '(', ')', '*', '+', ':', '<', '>', '?',
                 '@', '^', '_', '{', '|', '}', '~' -> true;
            default -> false;
        };
    }

    private static int keyCodeFor(char c) {
        if (c >= 'a' && c <= 'z') {
            return KeyEvent.VK_A + (c - 'a');
        }
        if (c >= 'A' && c <= 'Z') {
            return KeyEvent.VK_A + (c - 'A');
        }
        if (c >= '0' && c <= '9') {
            return KeyEvent.VK_0 + (c - '0');
        }
        return switch (c) {
            case ' ' -> KeyEvent.VK_SPACE;
            case '!' -> KeyEvent.VK_1;
            case '"' -> KeyEvent.VK_QUOTE;
            case '#' -> KeyEvent.VK_3;
            case '$' -> KeyEvent.VK_4;
            case '%' -> KeyEvent.VK_5;
            case '&' -> KeyEvent.VK_7;
            case '\'' -> KeyEvent.VK_QUOTE;
            case '(' -> KeyEvent.VK_9;
            case ')' -> KeyEvent.VK_0;
            case '*' -> KeyEvent.VK_8;
            case '+' -> KeyEvent.VK_EQUALS;
            case ',' -> KeyEvent.VK_COMMA;
            case '-' -> KeyEvent.VK_MINUS;
            case '.' -> KeyEvent.VK_PERIOD;
            case '/' -> KeyEvent.VK_SLASH;
            case ':' -> KeyEvent.VK_SEMICOLON;
            case ';' -> KeyEvent.VK_SEMICOLON;
            case '<' -> KeyEvent.VK_COMMA;
            case '=' -> KeyEvent.VK_EQUALS;
            case '>' -> KeyEvent.VK_PERIOD;
            case '?' -> KeyEvent.VK_SLASH;
            case '@' -> KeyEvent.VK_2;
            case '[' -> KeyEvent.VK_OPEN_BRACKET;
            case '\\' -> KeyEvent.VK_BACK_SLASH;
            case ']' -> KeyEvent.VK_CLOSE_BRACKET;
            case '^' -> KeyEvent.VK_6;
            case '_' -> KeyEvent.VK_MINUS;
            case '`' -> KeyEvent.VK_BACK_QUOTE;
            case '{' -> KeyEvent.VK_OPEN_BRACKET;
            case '|' -> KeyEvent.VK_BACK_SLASH;
            case '}' -> KeyEvent.VK_CLOSE_BRACKET;
            case '~' -> KeyEvent.VK_BACK_QUOTE;
            default -> throw new IllegalArgumentException("Unsupported character: " + c);
        };
    }

    private boolean waitForFocus(String expectedTitle, long timeoutMs) {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        do {
            TaskCancellation.check();
            if (expectedTitle.equalsIgnoreCase(activeTitle())) {
                return true;
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                TaskCancellation.check();
                return false;
            }
        } while (System.nanoTime() < deadline);
        return false;
    }

    private String activeTitle() {
        OSAdapterRegistry registry = adapters;
        if (registry == null) {
            return "";
        }
        try {
            OSAdapter adapter = registry.current();
            if (adapter == null) {
                return "";
            }
            String title = adapter.getActiveWindowTitle();
            return title == null ? "" : title.trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private void clearObservation(Observation observation) {
        synchronized (this) {
            if (latest == observation) {
                latest = null;
                latestCapturedNanos = 0L;
            }
        }
    }

    private long ageSeconds() {
        long nanos = latestCapturedNanos;
        return nanos == 0L ? 0L : (System.nanoTime() - nanos) / 1_000_000_000L;
    }

    private String blocked(String message) {
        lastOutcome = message;
        return "BLOCKED: " + message;
    }

    private static boolean isKeyboardAction(String action) {
        return "type_text".equals(action) || "key".equals(action);
    }

    private static boolean reliableTitle(String title) {
        return title != null && !title.isBlank()
                && !title.startsWith("Unknown")
                && !title.equals("Windows Foreground Application")
                && !title.equals("Linux Desktop Session");
    }

    private static void requireOnDisplay(int x, int y, ImageBounds bounds) throws IllegalArgumentException {
        if (bounds == null || !bounds.contains(x, y)) {
            throw new IllegalArgumentException("Coordinates are outside the observed display.");
        }
    }

    private static void requireOutsidePanel(int x, int y, Rectangle panel) {
        if (panel != null && panel.contains(x, y)) {
            throw new IllegalArgumentException("Coordinates are inside the protected JARVIS panel.");
        }
    }

    private static int requireInt(Object value, String name) {
        if (value instanceof Number number) {
            double d = number.doubleValue();
            if (d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(name + " must be a whole number.");
            }
            return (int) d;
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(name + " must be a whole number.");
            }
        }
        throw new IllegalArgumentException(name + " must be a whole number.");
    }

    private static String trimToNull(Object value) {
        if (!(value instanceof String text)) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Point pointer() {
        try {
            Point location = MouseInfo.getPointerInfo() == null ? null : MouseInfo.getPointerInfo().getLocation();
            return location == null ? null : new Point(location);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static BufferedImage scaleToLogical(BufferedImage source, int width, int height) {
        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return scaled;
    }

    private static boolean isAllBlack(BufferedImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        if (width == 0 || height == 0) {
            return true;
        }
        int stepX = Math.max(1, width / 16);
        int stepY = Math.max(1, height / 16);
        for (int y = 0; y < height; y += stepY) {
            for (int x = 0; x < width; x += stepX) {
                if ((image.getRGB(x, y) & 0x00FFFFFF) != 0) {
                    return false;
                }
            }
        }
        return true;
    }

    private static String encodePng(BufferedImage image) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(image, "png", out);
        } catch (IOException e) {
            throw new IllegalStateException("Screen capture could not be encoded as PNG: " + e.getMessage(), e);
        }
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }

    private static boolean isMac() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    private static boolean isWayland() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux")) {
            return false;
        }
        String wayland = System.getenv("WAYLAND_DISPLAY");
        String session = System.getenv("XDG_SESSION_TYPE");
        return (wayland != null && !wayland.isBlank()) || "wayland".equalsIgnoreCase(session);
    }
}
