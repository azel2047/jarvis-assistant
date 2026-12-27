package com.jarvis.ai;

import com.jarvis.core.TaskCancellation;
import com.jarvis.security.SecretManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ProviderCancellationTest {
    @TempDir Path tempDir;

    @Test
    void cancellationClosesBlockedSuccessAndErrorBodiesForEveryProvider() throws Exception {
        SecretManager secrets = new SecretManager(tempDir.resolve("vault.json"));
        secrets.storeSecret("TEST_KEY", "test-key-not-for-network");
        List<LLMProvider> providers = List.of(
                new CloudAIProvider("test", "http://localhost", "test", "test", "TEST_KEY", secrets, 5),
                new OllamaCloudProvider("http://localhost", "test", "test", "TEST_KEY", secrets, 5),
                new OllamaProvider("http://localhost", "test", "test", "test", 5));
        for (LLMProvider provider : providers) {
            for (int status : List.of(200, 500)) {
                BlockingBody body = new BlockingBody();
                HttpClient client = mock(HttpClient.class);
                HttpResponse<?> response = mock(HttpResponse.class);
                doReturn(body).when(response).body();
                when(response.statusCode()).thenReturn(status);
                doReturn(response).when(client).send(any(), any());
                var field = provider.getClass().getDeclaredField("httpClient");
                field.setAccessible(true);
                field.set(provider, client);
                CompletableFuture<TaskCancellation> scopeReady = new CompletableFuture<>();
                CompletableFuture<Throwable> result = new CompletableFuture<>();
                AtomicInteger tokens = new AtomicInteger();
                Thread worker = Thread.ofPlatform().daemon().start(() -> {
                    try (TaskCancellation scope = new TaskCancellation()) {
                        scopeReady.complete(scope);
                        try {
                            provider.streamGenerate(List.of(), 0, token -> tokens.incrementAndGet());
                            result.complete(null);
                        } catch (Throwable e) {
                            result.complete(e);
                        }
                    }
                });
                TaskCancellation scope = scopeReady.get(2, TimeUnit.SECONDS);
                try {
                    assertTrue(body.readStarted.await(2, TimeUnit.SECONDS));
                    scope.cancel();
                    assertInstanceOf(CancellationException.class, result.get(2, TimeUnit.SECONDS));
                    assertEquals(0, body.closed.getCount());
                    assertEquals(0, tokens.get());
                } finally {
                    scope.cancel();
                    body.close();
                    worker.join(2000);
                }
                assertFalse(worker.isAlive());
            }
        }
    }

    private static final class BlockingBody extends InputStream {
        final CountDownLatch readStarted = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);

        @Override public int read() throws IOException {
            readStarted.countDown();
            boolean interrupted = false;
            while (closed.getCount() != 0) {
                try { closed.await(); } catch (InterruptedException e) { interrupted = true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
            throw new IOException("closed");
        }

        @Override public void close() { closed.countDown(); }
    }
}
