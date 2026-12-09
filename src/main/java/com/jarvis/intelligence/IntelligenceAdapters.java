package com.jarvis.intelligence;

import java.time.OffsetDateTime;
import java.util.List;

public final class IntelligenceAdapters {

    private IntelligenceAdapters() {
    }

    public record SearchSnippet(String title, String summary, String url, String source, OffsetDateTime retrievedAt) {
    }

    public record SearchReport(boolean available, String query, List<SearchSnippet> results, String statusNote) {
    }

    public record WeatherReport(
            boolean available,
            String locationName,
            double temperatureCelsius,
            double windSpeedKmh,
            String conditionDescription,
            String sourceName,
            OffsetDateTime retrievedAt,
            String statusNote
    ) {
    }

    public record NewsHeadline(String title, String link, String publishedAt, String sourceName) {
    }

    public record NewsReport(boolean available, String sourceUrl, List<NewsHeadline> headlines, OffsetDateTime retrievedAt, String statusNote) {
    }

    public record CalendarEvent(String summary, String startIso, String endIso, String location) {
    }

    public record CalendarReport(boolean authorizedAndConfigured, List<CalendarEvent> events, String source, OffsetDateTime retrievedAt, String statusNote) {
    }

    public interface WebSearchProvider {
        SearchReport search(String query);
    }

    public interface WeatherProvider {
        WeatherReport fetchWeather(String cityOrQuery, double fallbackLat, double fallbackLon);
    }

    public interface NewsProvider {
        NewsReport fetchHeadlines(String feedUrl, int maxItems);
    }

    public interface CalendarProvider {
        CalendarReport fetchUpcomingEvents(int maxEvents);
    }
}
