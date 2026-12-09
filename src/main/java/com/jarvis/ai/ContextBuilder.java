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
            int start = Math.max(0, recentMessages.size() - 16);
            for (int i = start; i < recentMessages.size(); i++) {
                Message m = recentMessages.get(i);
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
}
