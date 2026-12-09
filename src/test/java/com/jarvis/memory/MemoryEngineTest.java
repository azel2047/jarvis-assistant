package com.jarvis.memory;

import com.jarvis.model.MemoryCategory;
import com.jarvis.model.MemoryItem;
import com.jarvis.security.AuditLogService;
import com.jarvis.security.SecretManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class MemoryEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void savesRetrievesSemanticallyAndBlocksSensitiveSecrets() {
        SecretManager secrets = new SecretManager(tempDir.resolve("vault.json"));
        AuditLogService audit = new AuditLogService(null, secrets);
        EmbeddingService embeddingService = new EmbeddingService(null);
        MemoryRepository repo = new MemoryRepository(null);
        MemoryExtractor extractor = new MemoryExtractor();
        ContextRetrievalService retrieval = new ContextRetrievalService(repo, embeddingService);

        MemoryService service = new MemoryService(repo, extractor, embeddingService, retrieval, audit, true, 365);

        // 1. Explicit English extraction
        Optional<MemoryItem> m1 = service.tryExtractAndSave(1L, "Hey JARVIS, remember that I prefer using PostgreSQL for backend systems.");
        assertTrue(m1.isPresent());
        assertEquals(MemoryCategory.USER_PREFERENCE, m1.get().category());

        // 2. Explicit Indonesian extraction
        Optional<MemoryItem> m2 = service.tryExtractAndSave(1L, "JARVIS, ingat bahwa proyek ORBIT menggunakan Java 21.");
        assertTrue(m2.isPresent());

        // 3. Sensitive secret MUST be rejected
        Optional<MemoryItem> rejected = service.tryExtractAndSave(1L, "Remember that my API key is sk-1234567890abcdefghijklmnop");
        assertTrue(rejected.isEmpty());

        // 4. Semantic + keyword retrieval
        List<MemoryItem> matches = service.retrieveRelevantForContext(1L, "Which database do I prefer for backend?", 5);
        assertFalse(matches.isEmpty());
        assertTrue(matches.get(0).content().contains("PostgreSQL"));

        // 5. Disable memory toggle stops persistence
        service.setMemoryEnabled(false);
        assertTrue(service.saveMemory(1L, MemoryCategory.USER_NOTE, "test", "Should not save", 5, "TEST").isEmpty());
    }
}
