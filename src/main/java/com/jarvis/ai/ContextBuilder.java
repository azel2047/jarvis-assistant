package com.jarvis.ai;

import com.jarvis.ai.LLMProvider.ChatTurn;
import com.jarvis.model.MemoryItem;
import com.jarvis.model.Message;
import com.jarvis.model.Project;
import com.jarvis.security.PromptInjectionGuard;
import com.jarvis.util.OSDetector;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Constructs grounded multi-turn LLM context incorporating system prompt, platform telemetry,
 * relevant long-term memories, active projects, untrusted data isolation, and conversation history.
 */
public class ContextBuilder {

    private final PromptManager promptManager;
    private final PromptInjectionGuard injectionGuard;

    public ContextBuilder(PromptManager promptManager, PromptInjectionGuard injectionGuard) {
        this.promptManager = promptManager;
        this.injectionGuard = injectionGuard;
    }

    public List<ChatTurn> buildConversationContext(String toolCatalog,
                                                   List<MemoryItem> relevantMemories,
                                                   List<Project> activeProjects,
                                                   List<Message> recentMessages,
                                                   String untrustedExternalContext,
                                                   String currentUserMessage) {
        List<ChatTurn> turns = new ArrayList<>();

        StringBuilder sys = new StringBuilder(promptManager.buildSystemPrompt(toolCatalog));
        sys.append("\n\nRUNTIME ENVIRONMENT:\n")
                .append("- Operating System: ").append(OSDetector.current()).append(" (").append(System.getProperty("os.name")).append(")\n")
                .append("- Local Timestamp: ").append(ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)).append("\n");

        if (relevantMemories != null && !relevantMemories.isEmpty()) {
            sys.append("\nRELEVANT OPERATOR MEMORIES:\n");
            for (MemoryItem mem : relevantMemories) {
                sys.append("- [").append(mem.category().name()).append("] ")
                        .append(mem.memoryKey()).append(": ").append(mem.content()).append("\n");
            }
        }

        if (activeProjects != null && !activeProjects.isEmpty()) {
            sys.append("\nREGISTERED PROJECTS:\n");
            for (Project proj : activeProjects) {
                sys.append("- ").append(proj.name()).append(" (").append(proj.rootPath()).append(") — ")
                        .append(proj.description() == null ? "" : proj.description()).append("\n");
            }
        }

        turns.add(new ChatTurn("SYSTEM", sys.toString()));

        if (recentMessages != null) {
            List<Message> cleanHistory = filterCorruptedHistory(recentMessages);
            int start = Math.max(0, cleanHistory.size() - 12);
            for (int i = start; i < cleanHistory.size(); i++) {
                Message m = cleanHistory.get(i);
                if ("TOOL".equalsIgnoreCase(m.role())) {
                    turns.add(new ChatTurn("USER", "[VERIFIED_TOOL_RESULT tool=\"" + m.toolName() + "\" status=\"" + m.toolStatus() + "\"]\n" + m.content()));
                } else {
                    turns.add(new ChatTurn(m.role(), m.content()));
                }
            }
        }

        StringBuilder userPayload = new StringBuilder();
        if (untrustedExternalContext != null && !untrustedExternalContext.isBlank()) {
            var inspected = injectionGuard.inspectUntrustedData("external_context", untrustedExternalContext);
            userPayload.append(inspected.sanitizedContent()).append("\n\n");
        }
        userPayload.append(currentUserMessage == null ? "" : currentUserMessage);

        turns.add(new ChatTurn("USER", userPayload.toString()));
        return turns;
    }

    /**
     * Excludes failed direct-intent misread noise (e.g. bogus app-not-installed dumps or offline error walls)
     * so corrupted STT turns do not poison subsequent LLM reasoning.
     */
    static List<Message> filterCorruptedHistory(List<Message> messages) {
        List<Message> filtered = new ArrayList<>(messages.size());
        for (int i = 0; i < messages.size(); i++) {
            Message m = messages.get(i);
            String c = m.content() == null ? "" : m.content();
            if (isCorruptedDiagnosticNoise(c)) {
                // Also drop the immediately preceding misheard USER turn if it triggered this direct error
                if (!filtered.isEmpty() && "USER".equalsIgnoreCase(filtered.get(filtered.size() - 1).role())) {
                    filtered.remove(filtered.size() - 1);
                }
                continue;
            }
            if ("TOOL".equalsIgnoreCase(m.role()) && "FAILED".equalsIgnoreCase(m.toolStatus()) && c.contains("is not installed or registered")) {
                continue;
            }
            filtered.add(m);
        }
        return filtered;
    }

    private static boolean isCorruptedDiagnosticNoise(String content) {
        return content.startsWith("Failed (exit 1): Application '")
                || content.contains("Relevant stored memories available locally while AI inference is offline:");
    }
}
