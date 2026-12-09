package com.jarvis.intelligence;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.intelligence.IntelligenceAdapters.WeatherProvider;
import com.jarvis.intelligence.IntelligenceAdapters.WeatherReport;
import com.jarvis.util.JsonUtil;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;

/**
 * Real weather adapter using Open-Meteo geocoding & forecast APIs with explicit source and timestamp attribution.
 * Never fabricates weather data when offline.
 */
public class OpenMeteoWeatherAdapter implements WeatherProvider {

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Override
    public WeatherReport fetchWeather(String cityOrQuery, double fallbackLat, double fallbackLon) {
        OffsetDateTime now = OffsetDateTime.now();
        double lat = fallbackLat;
        double lon = fallbackLon;
        String resolvedName = (cityOrQuery == null || cityOrQuery.isBlank()) ? "Configured Location" : cityOrQuery.trim();

        try {
            if (cityOrQuery != null && !cityOrQuery.isBlank()) {
                String encoded = URLEncoder.encode(cityOrQuery.trim(), StandardCharsets.UTF_8);
                HttpRequest geoReq = HttpRequest.newBuilder()
                        .uri(URI.create("https://geocoding-api.open-meteo.com/v1/search?name=" + encoded + "&count=1&language=en&format=json"))
                        .timeout(Duration.ofSeconds(5))
                        .GET()
                        .build();
                HttpResponse<String> geoResp = httpClient.send(geoReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (geoResp.statusCode() == 200) {
                    JsonNode first = JsonUtil.readTree(geoResp.body()).path("results").path(0);
                    if (!first.isMissingNode()) {
                        lat = first.path("latitude").asDouble(fallbackLat);
                        lon = first.path("longitude").asDouble(fallbackLon);
                        String country = first.path("country").asText("");
                        resolvedName = first.path("name").asText(resolvedName) + (country.isBlank() ? "" : ", " + country);
                    }
                }
            }

            String forecastUrl = String.format(
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current_weather=true",
                    lat, lon
            );
            HttpRequest wxReq = HttpRequest.newBuilder()
                    .uri(URI.create(forecastUrl))
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<String> wxResp = httpClient.send(wxReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (wxResp.statusCode() >= 400) {
                return new WeatherReport(false, resolvedName, 0, 0, "Unavailable", "Open-Meteo API", now,
                        "Weather provider returned HTTP " + wxResp.statusCode());
            }

            JsonNode current = JsonUtil.readTree(wxResp.body()).path("current_weather");
            if (current.isMissingNode()) {
                return new WeatherReport(false, resolvedName, 0, 0, "Unavailable", "Open-Meteo API", now,
                        "Weather provider payload did not include current_weather");
            }

            double tempC = current.path("temperature").asDouble();
            double windKmh = current.path("windspeed").asDouble();
            int code = current.path("weathercode").asInt(-1);
            return new WeatherReport(
                    true,
                    resolvedName,
                    tempC,
                    windKmh,
                    describeWmoCode(code),
                    "Open-Meteo (api.open-meteo.com)",
                    now,
                    "Live telemetry retrieved"
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new WeatherReport(false, resolvedName, 0, 0, "Unavailable", "Open-Meteo", now, "Interrupted");
        } catch (Exception e) {
            return new WeatherReport(false, resolvedName, 0, 0, "Unavailable", "Open-Meteo", now,
                    "Weather provider unreachable (offline or network restricted): " + e.getMessage());
        }
    }

    private String describeWmoCode(int code) {
        return switch (code) {
            case 0 -> "Clear sky";
            case 1, 2, 3 -> "Partly cloudy";
            case 45, 48 -> "Fog";
            case 51, 53, 55 -> "Drizzle";
            case 61, 63, 65 -> "Rain";
            case 71, 73, 75 -> "Snowfall";
            case 80, 81, 82 -> "Rain showers";
            case 95, 96, 99 -> "Thunderstorm";
            default -> "Weather code " + code;
        };
    }
}
