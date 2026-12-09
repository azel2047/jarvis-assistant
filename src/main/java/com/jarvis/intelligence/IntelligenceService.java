package com.jarvis.intelligence;

import com.jarvis.config.SecureConfigurationService;
import com.jarvis.dao.ProjectTaskDao;
import com.jarvis.intelligence.IntelligenceAdapters.CalendarProvider;
import com.jarvis.intelligence.IntelligenceAdapters.CalendarReport;
import com.jarvis.intelligence.IntelligenceAdapters.NewsProvider;
import com.jarvis.intelligence.IntelligenceAdapters.NewsReport;
import com.jarvis.intelligence.IntelligenceAdapters.SearchReport;
import com.jarvis.intelligence.IntelligenceAdapters.WeatherProvider;
import com.jarvis.intelligence.IntelligenceAdapters.WeatherReport;
import com.jarvis.intelligence.IntelligenceAdapters.WebSearchProvider;
import com.jarvis.memory.MemoryService;
import com.jarvis.model.MemoryCategory;
import com.jarvis.model.MemoryItem;
import com.jarvis.model.Reminder;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * Unified Intelligence Center service uniting Web Search, Weather, News, World Time/Timezones,
 * Authorized Calendar events, Reminders (with live due alerts), and Personal Notes.
 */
public class IntelligenceService implements AutoCloseable {

    private static final DateTimeFormatter CLOCK_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z");

    private final SecureConfigurationService config;
    private final ProjectTaskDao projectTaskDao;
    private final MemoryService memoryService;

    private volatile WebSearchProvider webSearchProvider;
    private volatile WeatherProvider weatherProvider;
    private volatile NewsProvider newsProvider;
    private volatile CalendarProvider calendarProvider;

    private final List<Reminder> fallbackReminders = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService reminderPoller = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "jarvis-reminder-poller");
        t.setDaemon(true);
        return t;
    });

    public IntelligenceService(SecureConfigurationService config,
                               ProjectTaskDao projectTaskDao,
                               MemoryService memoryService,
                               WebSearchProvider webSearchProvider,
                               WeatherProvider weatherProvider,
                               NewsProvider newsProvider,
                               CalendarProvider calendarProvider) {
        this.config = config;
        this.projectTaskDao = projectTaskDao;
        this.memoryService = memoryService;
        this.webSearchProvider = webSearchProvider;
        this.weatherProvider = weatherProvider;
        this.newsProvider = newsProvider;
        this.calendarProvider = calendarProvider;
    }

    public void startReminderMonitor(long userId, BiConsumer<String, String> notificationHandler) {
        reminderPoller.scheduleAtFixedRate(() -> {
            if (projectTaskDao == null) {
                return;
            }
            try {
                List<Reminder> dueList = projectTaskDao.pollDueReminders(userId);
                for (Reminder r : dueList) {
                    if (notificationHandler != null) {
                        notificationHandler.accept("Reminder Due: " + r.title(),
                                r.notes() == null || r.notes().isBlank() ? "Scheduled for " + r.remindAt() : r.notes());
                    }
                }
            } catch (Exception ignored) {
            }
        }, 10, 20, TimeUnit.SECONDS);
    }

    public SearchReport searchWeb(String query) {
        return webSearchProvider.search(query);
    }

    public WeatherReport getWeather(String optionalCity) {
        String city = (optionalCity == null || optionalCity.isBlank())
                ? config.getString("jarvis.intelligence.defaultCity", "Jakarta")
                : optionalCity;
        double lat = config.getDouble("jarvis.intelligence.defaultLatitude", -6.2088);
        double lon = config.getDouble("jarvis.intelligence.defaultLongitude", 106.8456);
        return weatherProvider.fetchWeather(city, lat, lon);
    }

    public NewsReport getLatestNews(int maxHeadlines) {
        String feed = config.getString("jarvis.intelligence.newsFeedUrl", "https://hnrss.org/frontpage");
        return newsProvider.fetchHeadlines(feed, maxHeadlines);
    }

    public Map<String, String> getWorldClocks() {
        Map<String, String> clocks = new LinkedHashMap<>();
        List<String> zones = List.of(
                ZoneId.systemDefault().getId(),
                "UTC",
                "Asia/Jakarta",
                "America/New_York",
                "Europe/London",
                "Asia/Tokyo"
        );
        for (String z : zones) {
            try {
                ZonedDateTime zdt = ZonedDateTime.now(ZoneId.of(z));
                clocks.put(z, zdt.format(CLOCK_FMT));
            } catch (Exception ignored) {
            }
        }
        return clocks;
    }

    public CalendarReport getCalendarEvents(int maxEvents) {
        return calendarProvider.fetchUpcomingEvents(maxEvents);
    }

    public CalendarProvider calendarProvider() {
        return calendarProvider;
    }

    public Reminder createReminder(long userId, String title, String notes, OffsetDateTime remindAt, String recurrence) {
        if (projectTaskDao != null) {
            try {
                return projectTaskDao.createReminder(userId, title, notes, remindAt, recurrence);
            } catch (SQLException ignored) {
            }
        }
        Reminder local = new Reminder(
                System.currentTimeMillis(), userId, title, notes, remindAt, false, false,
                recurrence == null ? "NONE" : recurrence, OffsetDateTime.now()
        );
        fallbackReminders.add(local);
        return local;
    }

    public List<Reminder> listReminders(long userId) {
        if (projectTaskDao != null) {
            try {
                return projectTaskDao.listActiveReminders(userId);
            } catch (SQLException ignored) {
            }
        }
        return new ArrayList<>(fallbackReminders);
    }

    public void dismissReminder(long reminderId) {
        fallbackReminders.removeIf(r -> r.id() == reminderId);
        if (projectTaskDao != null) {
            try {
                projectTaskDao.dismissReminder(reminderId);
            } catch (SQLException ignored) {
            }
        }
    }

    public List<MemoryItem> listPersonalNotes(long userId) {
        return memoryService.listMemories(userId, MemoryCategory.USER_NOTE);
    }

    public void savePersonalNote(long userId, String title, String body) {
        memoryService.saveMemory(userId, MemoryCategory.USER_NOTE, title, body, 7, "INTELLIGENCE_NOTES");
    }

    @Override
    public void close() {
        reminderPoller.shutdownNow();
    }
}
