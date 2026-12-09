package com.jarvis.ai;

import com.jarvis.ai.LLMProvider.ChatTurn;
import com.jarvis.security.NativeCredentialBackend;
import com.jarvis.security.SecretManager;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** Mock-server tests only: no real Ollama Cloud call and no real credentials are used. */
class OllamaCloudProviderTest {

    static final String KEY = "ollama_testkey_1234567890abcdef";

    /** In-memory native backend to prove native-first lookup and fallback behaviour. */
    static class FakeBackend implements NativeCredentialBackend {
        final Map<String, String> store = new HashMap<>();
        boolean available = true;
        public String backendName() { return "Fake"; }
        public boolean isAvailable() { return available; }
        public boolean store(String k, String s) { if (!available) return false; store.put(k, s); return true; }
        public Optional<String> retrieve(String k) { return available ? Optional.ofNullable(store.get(k)) : Optional.empty(); }
        public boolean delete(String k) { return store.remove(k) != null; }
    }

    @TempDir Path tmp;
    HttpServer server;
    String base;
    SecretManager secrets;
    volatile int status = 200;
    volatile String lastAuth;

    @BeforeEach
    void start() throws Exception {
        secrets = new SecretManager(tmp.resolve("vault.enc.json"), new FakeBackend());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", ex -> {
            lastAuth = ex.getRequestHeaders().getFirst("Authorization");
            reply(ex, status, "{\"data\":[{\"id\":\"gpt-oss:120b\"},{\"id\":\"qwen3-coder:480b\"}]}");
        });
        server.createContext("/v1/chat/completions", ex -> {
            lastAuth = ex.getRequestHeaders().getFirst("Authorization");
            String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (status != 200) { reply(ex, status, "{\"error\":\"nope " + KEY + "\"}"); return; }
            if (req.contains("\"stream\":true")) {
                reply(ex, 200, "data: {\"choices\":[{\"delta\":{\"content\":\"Cloud \"}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"content\":\"online.\"}}]}\n\ndata: [DONE]\n\n");
            } else {
                reply(ex, 200, "{\"choices\":[{\"message\":{\"content\":\"Hello sir\"}}]}");
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    @AfterEach
    void stop() { server.stop(0); }

    private static void reply(com.sun.net.httpserver.HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(b); }
    }

    private OllamaCloudProvider provider() {
        return new OllamaCloudProvider(base, "gpt-oss:120b", "nomic-embed-text",
                OllamaCloudProvider.SECRET_KEY_REF, secrets, 10);
    }

    @Test
    void defaultEndpointIsOllamaCloud() {
        assertEquals("https://ollama.com/v1", OllamaCloudProvider.DEFAULT_ENDPOINT);
    }

    @Test
    void missingKeyIsReportedHonestly() {
        var h = provider().checkHealth();
        assertFalse(h.online());
        assertTrue(h.statusMessage().contains("not configured"));
        assertThrows(IOException.class, () -> provider().generate(List.of(new ChatTurn("user", "hi")), 0.2));
    }

    @Test
    void bearerAuthDiscoveryGenerateAndStream() throws Exception {
        secrets.storeSecret(OllamaCloudProvider.SECRET_KEY_REF, KEY);
        OllamaCloudProvider p = provider();
        var h = p.checkHealth();
        assertTrue(h.online(), h.statusMessage());
        assertEquals("Bearer " + KEY, lastAuth);
        assertTrue(p.listModels().contains("qwen3-coder:480b"));
        assertEquals("Hello sir", p.generate(List.of(new ChatTurn("user", "hi")), 0.2).content());

        List<String> tokens = new ArrayList<>();
        var r = p.streamGenerate(List.of(new ChatTurn("user", "hi")), 0.2, tokens::add);
        assertEquals(List.of("Cloud ", "online."), tokens);
        assertEquals("Cloud online.", r.content());
    }

    @Test
    void authAndRateErrorsAreExplainedAndNeverLeakKey() {
        secrets.storeSecret(OllamaCloudProvider.SECRET_KEY_REF, KEY);
        for (int code : new int[]{401, 403, 404, 429, 500}) {
            status = code;
            IOException e = assertThrows(IOException.class,
                    () -> provider().generate(List.of(new ChatTurn("user", "hi")), 0.2));
            assertFalse(e.getMessage().contains(KEY), "key leaked for HTTP " + code);
            assertTrue(e.getMessage().contains(String.valueOf(code)) || e.getMessage().length() > 10);
        }
        status = 401;
        var h = provider().checkHealth();
        assertFalse(h.online());
        assertFalse(h.statusMessage().contains(KEY));
    }

    @Test
    void unreachableHostFailsWithoutFakeSuccess() {
        secrets.storeSecret(OllamaCloudProvider.SECRET_KEY_REF, KEY);
        OllamaCloudProvider p = new OllamaCloudProvider("http://127.0.0.1:1/v1", "m", null,
                null, secrets, 5);
        assertFalse(p.checkHealth().online());
        assertThrows(IOException.class, () -> p.generate(List.of(new ChatTurn("user", "hi")), 0.1));
    }
}
