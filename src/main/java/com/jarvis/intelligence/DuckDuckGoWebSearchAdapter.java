package com.jarvis.intelligence;

import com.fasterxml.jackson.databind.JsonNode;
import com.jarvis.intelligence.IntelligenceAdapters.SearchReport;
import com.jarvis.intelligence.IntelligenceAdapters.SearchSnippet;
import com.jarvis.intelligence.IntelligenceAdapters.WebSearchProvider;
import com.jarvis.util.JsonUtil;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Web & General Knowledge search adapter querying DuckDuckGo Instant Answer API and Wikipedia REST API.
 * Reports honestly if offline or if no verified public records match; never fabricates results.
 */
public class DuckDuckGoWebSearchAdapter implements WebSearchProvider {

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Override
    public SearchReport search(String query) {
        if (query == null || query.isBlank()) {
            return new SearchReport(false, "", List.of(), "Search query is empty.");
        }
        OffsetDateTime now = OffsetDateTime.now();
        List<SearchSnippet> results = new ArrayList<>();
        String encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8);

        boolean anyNetworkSuccess = false;
        String lastError = "";

        // 1. DuckDuckGo Instant Answer JSON endpoint
        try {
            HttpRequest ddgReq = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.duckduckgo.com/?q=" + encoded + "&format=json&no_html=1&skip_disambig=1"))
                    .header("User-Agent", "JARVIS-Desktop-Assistant/1.0")
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(ddgReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 200) {
                anyNetworkSuccess = true;
                JsonNode root = JsonUtil.readTree(resp.body());
                String abstractText = root.path("AbstractText").asText("");
                String abstractUrl = root.path("AbstractURL").asText("");
                String heading = root.path("Heading").asText(query);
                if (!abstractText.isBlank()) {
                    results.add(new SearchSnippet(heading, abstractText, abstractUrl, "DuckDuckGo Instant Answer", now));
                }
                JsonNode related = root.path("RelatedTopics");
                if (related.isArray()) {
                    for (JsonNode topic : related) {
                        if (results.size() >= 6) {
                            break;
                        }
                        String text = topic.path("Text").asText("");
                        String firstUrl = topic.path("FirstURL").asText("");
                        if (!text.isBlank()) {
                            results.add(new SearchSnippet(
                                    text.length() > 70 ? text.substring(0, 70) + "..." : text,
                                    text,
                                    firstUrl,
                                    "DuckDuckGo Related",
                                    now
                            ));
                        }
                    }
                }
            }
        } catch (Exception e) {
            lastError = e.getMessage();
        }

        // 2. Wikipedia OpenSearch + Summary fallback for general knowledge
        if (results.size() < 3) {
            try {
                HttpRequest wikiReq = HttpRequest.newBuilder()
                        .uri(URI.create("https://en.wikipedia.org/w/api.php?action=opensearch&search=" + encoded + "&limit=3&namespace=0&format=json"))
                        .header("User-Agent", "JARVIS-Desktop-Assistant/1.0")
                        .timeout(Duration.ofSeconds(6))
                        .GET()
                        .build();
                HttpResponse<String> wikiResp = httpClient.send(wikiReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (wikiResp.statusCode() == 200) {
                    anyNetworkSuccess = true;
                    JsonNode arr = JsonUtil.readTree(wikiResp.body());
                    if (arr.isArray() && arr.size() >= 4) {
                        JsonNode titles = arr.get(1);
                        JsonNode descs = arr.get(2);
                        JsonNode links = arr.get(3);
                        for (int i = 0; i < titles.size(); i++) {
                            String title = titles.get(i).asText("");
                            String link = i < links.size() ? links.get(i).asText("") : "";
                            String desc = (i < descs.size() && !descs.get(i).asText("").isBlank())
                                    ? descs.get(i).asText()
                                    : "Wikipedia reference article: " + title;
                            if (!title.isBlank()) {
                                results.add(new SearchSnippet(title, desc, link, "Wikipedia API", now));
                            }
                        }
                    }
                }
            } catch (Exception e) {
                lastError = e.getMessage();
            }
        }

        if (!anyNetworkSuccess) {
            return new SearchReport(false, query, List.of(),
                    "External web search unavailable (host offline or network restricted: " + lastError + "). No fabricated results returned.");
        }
        return new SearchReport(true, query, results,
                results.isEmpty() ? "Connected to search providers, but no instant entries matched '" + query + "'." : "Retrieved " + results.size() + " sourced entries.");
    }
}
