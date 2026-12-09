package com.jarvis.intelligence;

import com.jarvis.intelligence.IntelligenceAdapters.CalendarEvent;
import com.jarvis.intelligence.IntelligenceAdapters.CalendarProvider;
import com.jarvis.intelligence.IntelligenceAdapters.CalendarReport;
import com.jarvis.util.OSDetector;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Calendar integration adapter supporting user-authorized local `.ics` files or authenticated private iCal/CalDAV URLs.
 * Enforces explicit user authorization before reading calendar accounts.
 */
public class ICalendarAdapter implements CalendarProvider {

    private volatile boolean explicitlyAuthorized;
    private volatile String icsSourcePathOrUrl;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public ICalendarAdapter(boolean explicitlyAuthorized, String icsSourcePathOrUrl) {
        this.explicitlyAuthorized = explicitlyAuthorized;
        this.icsSourcePathOrUrl = icsSourcePathOrUrl == null ? "" : icsSourcePathOrUrl.trim();
    }

    public void configureCalendar(boolean authorized, String sourcePathOrUrl) {
        this.explicitlyAuthorized = authorized;
        this.icsSourcePathOrUrl = sourcePathOrUrl == null ? "" : sourcePathOrUrl.trim();
    }

    @Override
    public CalendarReport fetchUpcomingEvents(int maxEvents) {
        OffsetDateTime now = OffsetDateTime.now();
        if (!explicitlyAuthorized || icsSourcePathOrUrl.isBlank()) {
            return new CalendarReport(
                    false,
                    List.of(),
                    "Unconfigured",
                    now,
                    "Calendar integration requires explicit account permission and an authorized .ics path or URL in Intelligence Center."
            );
        }

        try {
            String rawIcs;
            if (icsSourcePathOrUrl.startsWith("https://") || icsSourcePathOrUrl.startsWith("http://")) {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(icsSourcePathOrUrl))
                        .timeout(Duration.ofSeconds(6))
                        .GET()
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() >= 400) {
                    return new CalendarReport(false, List.of(), icsSourcePathOrUrl, now, "Calendar endpoint returned HTTP " + resp.statusCode());
                }
                rawIcs = resp.body();
            } else {
                Path file = Path.of(OSDetector.expandUserPath(icsSourcePathOrUrl));
                if (!Files.exists(file)) {
                    return new CalendarReport(false, List.of(), file.toString(), now, "Calendar .ics file not found: " + file);
                }
                rawIcs = Files.readString(file, StandardCharsets.UTF_8);
            }

            List<CalendarEvent> events = parseIcsEvents(rawIcs, Math.max(1, maxEvents));
            return new CalendarReport(true, events, icsSourcePathOrUrl, now, "Loaded " + events.size() + " calendar events.");
        } catch (Exception e) {
            return new CalendarReport(false, List.of(), icsSourcePathOrUrl, now, "Failed loading calendar: " + e.getMessage());
        }
    }

    public static List<CalendarEvent> parseIcsEvents(String rawIcs, int limit) {
        List<CalendarEvent> events = new ArrayList<>();
        if (rawIcs == null || rawIcs.isBlank()) {
            return events;
        }
        boolean inEvent = false;
        String summary = "";
        String dtStart = "";
        String dtEnd = "";
        String location = "";

        for (String rawLine : rawIcs.split("\\r?\\n")) {
            String line = rawLine.trim();
            if ("BEGIN:VEVENT".equalsIgnoreCase(line)) {
                inEvent = true;
                summary = "";
                dtStart = "";
                dtEnd = "";
                location = "";
            } else if ("END:VEVENT".equalsIgnoreCase(line) && inEvent) {
                inEvent = false;
                if (!summary.isBlank()) {
                    events.add(new CalendarEvent(summary, dtStart, dtEnd, location));
                    if (events.size() >= limit) {
                        break;
                    }
                }
            } else if (inEvent) {
                if (line.startsWith("SUMMARY")) {
                    summary = valueAfterColon(line);
                } else if (line.startsWith("DTSTART")) {
                    dtStart = valueAfterColon(line);
                } else if (line.startsWith("DTEND")) {
                    dtEnd = valueAfterColon(line);
                } else if (line.startsWith("LOCATION")) {
                    location = valueAfterColon(line);
                }
            }
        }
        return events;
    }

    private static String valueAfterColon(String line) {
        int idx = line.indexOf(':');
        return idx >= 0 ? line.substring(idx + 1).trim() : "";
    }
}
