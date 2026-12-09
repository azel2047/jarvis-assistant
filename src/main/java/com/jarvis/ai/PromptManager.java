package com.jarvis.ai;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

public class PromptManager {

    private static final Map<String, String> PERSONALITY_DIRECTIVES = Map.of(
            "JARVIS_DEFAULT", "Maintain a composed, articulate, aerospace-grade executive tone with subtle dry wit and crisp precision.",
            "CONCISE_TECHNICAL", "Prioritize ultra-concise technical accuracy, bulleted telemetry, and zero conversational filler.",
            "WARM_COMPANION", "Be encouraging, approachable, clear, and thoughtful while maintaining strict factual accuracy."
    );

    private final String baseSystemPrompt;
    private volatile String activePersonality = "JARVIS_DEFAULT";

    public PromptManager() {
        this.baseSystemPrompt = loadBasePrompt();
    }

    private String loadBasePrompt() {
        try (InputStream in = getClass().getResourceAsStream("/prompts/system_core.txt")) {
            if (in != null) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
        }
        return "You are J.A.R.V.I.S, an intelligent bilingual (English & Indonesian) personal AI desktop assistant.";
    }

    public String buildSystemPrompt(String toolCatalogDescription) {
        String persona = PERSONALITY_DIRECTIVES.getOrDefault(activePersonality, PERSONALITY_DIRECTIVES.get("JARVIS_DEFAULT"));
        StringBuilder sb = new StringBuilder(baseSystemPrompt);
        sb.append("\n\nACTIVE PERSONALITY PROFILE (").append(activePersonality).append("):\n").append(persona);
        if (toolCatalogDescription != null && !toolCatalogDescription.isBlank()) {
            sb.append("\n\nAVAILABLE REGISTERED TOOLS:\n").append(toolCatalogDescription);
        }
        return sb.toString();
    }

    public String activePersonality() {
        return activePersonality;
    }

    public void setActivePersonality(String personality) {
        if (personality != null && PERSONALITY_DIRECTIVES.containsKey(personality)) {
            this.activePersonality = personality;
        }
    }

    public Map<String, String> availablePersonalities() {
        return PERSONALITY_DIRECTIVES;
    }
}
