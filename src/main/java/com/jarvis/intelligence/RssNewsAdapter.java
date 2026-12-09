package com.jarvis.intelligence;

import com.jarvis.intelligence.IntelligenceAdapters.NewsHeadline;
import com.jarvis.intelligence.IntelligenceAdapters.NewsProvider;
import com.jarvis.intelligence.IntelligenceAdapters.NewsReport;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Hardened XXE-safe RSS/Atom news feed adapter returning timestamped headlines and source attribution.
 */
public class RssNewsAdapter implements NewsProvider {

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Override
    public NewsReport fetchHeadlines(String feedUrl, int maxItems) {
        OffsetDateTime now = OffsetDateTime.now();
        String url = (feedUrl == null || feedUrl.isBlank()) ? "https://hnrss.org/frontpage" : feedUrl.trim();
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "JARVIS-Desktop-Assistant/1.0")
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() >= 400) {
                return new NewsReport(false, url, List.of(), now, "News feed returned HTTP " + resp.statusCode());
            }

            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(resp.body()));
            doc.getDocumentElement().normalize();

            String hostSource = URI.create(url).getHost();
            List<NewsHeadline> headlines = new ArrayList<>();
            NodeList items = doc.getElementsByTagName("item");
            if (items.getLength() == 0) {
                items = doc.getElementsByTagName("entry");
            }
            int limit = Math.min(Math.max(1, maxItems), items.getLength());
            for (int i = 0; i < limit; i++) {
                Element el = (Element) items.item(i);
                String title = childText(el, "title");
                String link = childText(el, "link");
                if (link.isBlank() && el.getElementsByTagName("link").getLength() > 0) {
                    link = ((Element) el.getElementsByTagName("link").item(0)).getAttribute("href");
                }
                String pubDate = childText(el, "pubDate");
                if (pubDate.isBlank()) {
                    pubDate = childText(el, "updated");
                }
                if (!title.isBlank()) {
                    headlines.add(new NewsHeadline(title, link, pubDate, hostSource));
                }
            }
            return new NewsReport(true, url, headlines, now, "Retrieved " + headlines.size() + " headlines from " + hostSource);
        } catch (Exception e) {
            return new NewsReport(false, url, List.of(), now,
                    "News feed unavailable (offline or unreachable): " + e.getMessage());
        }
    }

    private String childText(Element parent, String tag) {
        NodeList nodes = parent.getElementsByTagName(tag);
        if (nodes.getLength() == 0 || nodes.item(0) == null) {
            return "";
        }
        return nodes.item(0).getTextContent().trim();
    }
}
