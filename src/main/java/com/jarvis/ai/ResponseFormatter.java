package com.jarvis.ai;

import com.jarvis.security.SecretManager;

import java.util.regex.Pattern;

/**
 * Formats AI responses for UI presentation and synthesizes clean natural spoken sentences for TTS playback,
 * while guaranteeing secret redaction.
 */
public class ResponseFormatter {

    private static final Pattern TOOL_BLOCK_STRIP = Pattern.compile("```(?:tool_call|json)?\\s*\\{\\s*\"tool\"\\s*:.*?\\}\\s*```", Pattern.DOTALL);
    private static final Pattern BARE_TOOL_OBJECT = Pattern.compile("^\\s*\\{\\s*\"tool\"\\s*:.*\\}\\s*$", Pattern.DOTALL);
    private static final Pattern CODE_BLOCK_STRIP = Pattern.compile("```.*?```", Pattern.DOTALL);
    private static final Pattern MARKDOWN_SYMBOLS = Pattern.compile("[*_`#>~]+");

    private final SecretManager secretManager;

    public ResponseFormatter(SecretManager secretManager) {
        this.secretManager = secretManager;
    }

    public String formatForDisplay(String rawResponse) {
        if (rawResponse == null) {
            return "";
        }
        String withoutToolCalls = TOOL_BLOCK_STRIP.matcher(rawResponse).replaceAll("").trim();
        if (BARE_TOOL_OBJECT.matcher(withoutToolCalls).matches()) {
            withoutToolCalls = "";
        }
        return secretManager.redact(withoutToolCalls);
    }

    public String formatForSpeech(String displayResponse) {
        if (displayResponse == null || displayResponse.isBlank()) {
            return "";
        }
        String clean = secretManager.redact(displayResponse);
        clean = CODE_BLOCK_STRIP.matcher(clean).replaceAll("Code block omitted for voice output.");
        clean = MARKDOWN_SYMBOLS.matcher(clean).replaceAll("");
        clean = clean.replaceAll("\\s+", " ").trim();
        if (clean.length() > 600) {
            int cut = clean.lastIndexOf('.', 600);
            clean = clean.substring(0, cut > 120 ? cut + 1 : 600);
        }
        return clean;
    }
}
