package com.jarvis.ai;

import com.jarvis.ai.LLMProvider.ChatTurn;
import com.jarvis.security.SecretManager;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AIAdaptersHttpIntegrationTest {

    @TempDir
    Path tempDir;

    private HttpServer mockServer;
    private String baseUrl;

    @BeforeEach
    void startMockServer() throws Exception {
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        // Mock Ollama /api/tags and NDJSON streaming /api/chat
        mockServer.createContext("/api/tags", exchange -> {
            byte[] body = "{\"models\":[{\"name\":\"llama3.2:latest\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });

        mockServer.createContext("/api/chat", exchange -> {
            String ndjson = "{\"message\":{\"content\":\"All systems \"},\"done\":false}\n"
                    + "{\"message\":{\"content\":\"nominal.\"},\"done\":true}\n";
            byte[] body = ndjson.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });

        // Mock OpenAI-compatible SSE /v1/chat/completions
        mockServer.createContext("/v1/chat/completions", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!"Bearer sk-test-valid-1234567890".equals(auth)) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            String sse = "data: {\"choices\":[{\"delta\":{\"content\":\"Cloud \"}}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{\"content\":\"operational.\"}}]}\n\n"
                    + "data: [DONE]\n\n";
            byte[] body = sse.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });

        mockServer.start();
        baseUrl = "http://127.0.0.1:" + mockServer.getAddress().getPort();
    }

    @AfterEach
    void stopMockServer() {
        if (mockServer != null) {
            mockServer.stop(0);
        }
    }

    @Test
    void ollamaAdapterStreamsNdjsonAndListsModels() throws Exception {
        OllamaProvider ollama = new OllamaProvider(baseUrl, "llama3.2:latest", "llava", "nomic-embed-text", 10);
        assertEquals(List.of("llama3.2:latest"), ollama.listModels());

        List<String> tokens = new ArrayList<>();
        var resp = ollama.streamGenerate(List.of(new ChatTurn("USER", "Status?")), 0.2, tokens::add);
        assertEquals("All systems nominal.", resp.content());
        assertEquals(2, tokens.size());
    }

    @Test
    void cloudAdapterAuthenticatesViaSecretManagerAndStreamsSse() throws Exception {
        SecretManager sm = new SecretManager(tempDir.resolve("vault.json"));
        sm.storeSecret("TEST_CLOUD_KEY", "sk-test-valid-1234567890");

        CloudAIProvider cloud = new CloudAIProvider(
                "MockCloud", baseUrl + "/v1", "gpt-4o-mini", "text-embedding-3-small", "TEST_CLOUD_KEY", sm, 10
        );

        List<String> tokens = new ArrayList<>();
        var resp = cloud.streamGenerate(List.of(new ChatTurn("USER", "Ping")), 0.2, tokens::add);
        assertEquals("Cloud operational.", resp.content());
        assertEquals(2, tokens.size());
    }
}
