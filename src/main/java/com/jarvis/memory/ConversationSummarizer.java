package com.jarvis.memory;

import com.jarvis.ai.AIProviderRegistry;
import com.jarvis.ai.LLMProvider.ChatTurn;
import com.jarvis.model.Message;

import java.io.IOException;
import java.util.List;

public class ConversationSummarizer {

    private final AIProviderRegistry providerRegistry;

    public ConversationSummarizer(AIProviderRegistry providerRegistry) {
        this.providerRegistry = providerRegistry;
    }

    public String summarize(List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return "";
        }
        StringBuilder transcript = new StringBuilder();
        for (Message m : messages) {
            if ("USER".equalsIgnoreCase(m.role()) || "ASSISTANT".equalsIgnoreCase(m.role())) {
                transcript.append(m.role()).append(": ").append(m.content()).append("\n");
            }
        }

        if (providerRegistry != null) {
            try {
                List<ChatTurn> prompt = List.of(
                        new ChatTurn("SYSTEM", "Summarize the following conversation in 2 concise sentences capturing key user goals, decisions, and outcomes."),
                        new ChatTurn("USER", transcript.toString())
                );
                return providerRegistry.routeAndStream(prompt, transcript.toString(), 0.2, null).content().trim();
            } catch (IOException ignored) {
                // Fall back to deterministic extractive summary when offline
            }
        }

        Message firstUser = messages.stream().filter(m -> "USER".equalsIgnoreCase(m.role())).findFirst().orElse(messages.get(0));
        Message lastAssistant = messages.reversed().stream().filter(m -> "ASSISTANT".equalsIgnoreCase(m.role())).findFirst().orElse(messages.getLast());
        String q = truncate(firstUser.content(), 110);
        String a = truncate(lastAssistant.content(), 140);
        return "Topic: " + q + " | Latest outcome: " + a;
    }

    private String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        String singleLine = s.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= max ? singleLine : singleLine.substring(0, max) + "...";
    }
}
