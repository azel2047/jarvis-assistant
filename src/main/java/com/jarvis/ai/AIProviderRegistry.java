package com.jarvis.ai;

import com.jarvis.ai.LLMProvider.ChatTurn;
import com.jarvis.ai.LLMProvider.LLMResponse;
import com.jarvis.ai.LLMProvider.ProviderHealth;
import com.jarvis.model.AIMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Registry and hybrid AI router managing LOCAL, CLOUD, and HYBRID modes across:
 * - Ollama Local (http://127.0.0.1:11434)
 * - Ollama Cloud (https://ollama.com/v1)
 * - Generic OpenAI-Compatible Cloud providers
 *
 * Enforces strict privacy filtering, safe streaming fallback, and honest offline diagnostics.
 */
public class AIProviderRegistry {

    private static final Logger log = LoggerFactory.getLogger(AIProviderRegistry.class);

    private static final List<String> PRIVACY_SENSITIVE_KEYWORDS = List.of(
            "password", "secret", "private", "confidential", "ssn", "bank", "salary",
            "credential", "token", "rahasia", "pribadi", "kata sandi", "kredensial",
            ".env", "id_rsa", ".pem", "api_key", "apikey", "master_key"
    );

    private static final Pattern SENSITIVE_PAYLOAD_REGEX = Pattern.compile(
            "(?is)(-----BEGIN\\s+[A-Z ]*PRIVATE\\s+KEY-----|\\bsk-[a-zA-Z0-9_\\-]{14,}|\\bollama_[a-zA-Z0-9_\\-]{14,}|\\b\\d{4}[- ]?\\d{4}[- ]?\\d{4}[- ]?\\d{4}\\b)"
    );

    private final Map<String, LLMProvider> providers = new LinkedHashMap<>();
    private volatile AIMode currentMode;
    private volatile boolean allowCloudInHybrid;
    private volatile String localProviderId = "ollama-local";
    private volatile String activeCloudProviderId = "ollama-cloud";

    public AIProviderRegistry(AIMode initialMode, boolean allowCloudInHybrid) {
        this.currentMode = initialMode == null ? AIMode.HYBRID : initialMode;
        this.allowCloudInHybrid = allowCloudInHybrid;
    }

    public synchronized void registerProvider(LLMProvider provider) {
        providers.put(provider.providerId(), provider);
        if (provider.isLocal()) {
            this.localProviderId = provider.providerId();
        } else if (!providers.containsKey(activeCloudProviderId) || providers.get(activeCloudProviderId).isLocal()) {
            this.activeCloudProviderId = provider.providerId();
        }
    }

    public synchronized LLMProvider getProvider(String providerId) {
        return providers.get(providerId);
    }

    public synchronized List<LLMProvider> listCloudProviders() {
        List<LLMProvider> list = new ArrayList<>();
        for (LLMProvider p : providers.values()) {
            if (!p.isLocal()) {
                list.add(p);
            }
        }
        return list;
    }

    public synchronized LLMProvider localProvider() {
        LLMProvider local = providers.get(localProviderId);
        return local != null && local.isLocal() ? local : null;
    }

    public synchronized LLMProvider cloudProvider() {
        LLMProvider selected = providers.get(activeCloudProviderId);
        if (selected != null && !selected.isLocal()) {
            return selected;
        }
        for (LLMProvider p : providers.values()) {
            if (!p.isLocal()) {
                return p;
            }
        }
        return null;
    }

    public String activeCloudProviderId() {
        LLMProvider cloud = cloudProvider();
        return cloud != null ? cloud.providerId() : activeCloudProviderId;
    }

    public synchronized void setActiveCloudProviderId(String providerId) {
        LLMProvider target = providers.get(providerId);
        if (target != null && !target.isLocal()) {
            this.activeCloudProviderId = providerId;
            log.info("Selected active Cloud AI provider: {} ({})", target.displayName(), target.providerId());
        }
    }

    public AIMode currentMode() {
        return currentMode;
    }

    public void setCurrentMode(AIMode mode) {
        if (mode != null) {
            this.currentMode = mode;
            log.info("Switched J.A.R.V.I.S AI routing mode to {}", mode);
        }
    }

    public boolean isAllowCloudInHybrid() {
        return allowCloudInHybrid;
    }

    public void setAllowCloudInHybrid(boolean allowCloudInHybrid) {
        this.allowCloudInHybrid = allowCloudInHybrid;
    }

    public record RoutingSelection(LLMProvider primary, LLMProvider fallback, String routingReason) {
    }

    public RoutingSelection selectProviderForQuery(String userPrompt) {
        return selectProviderForQuery(userPrompt, isPrivacySensitive(userPrompt));
    }

    private RoutingSelection selectProviderForQuery(String userPrompt, boolean privacySensitive) {
        LLMProvider local = localProvider();
        LLMProvider cloud = cloudProvider();

        return switch (currentMode) {
            case LOCAL -> new RoutingSelection(local, null, "LOCAL mode strictly enforces local Ollama inference.");
            case CLOUD -> new RoutingSelection(cloud, local, "CLOUD mode selected (" + (cloud != null ? cloud.displayName() : "unconfigured") + ") with local fallback.");
            case HYBRID -> {
                if (privacySensitive) {
                    yield new RoutingSelection(local, null, "HYBRID privacy guard: sensitive content kept strictly on local machine.");
                }
                if (!allowCloudInHybrid) {
                    yield new RoutingSelection(local, null, "HYBRID mode (cloud transmission disabled by privacy policy; staying local).");
                }
                if (isComplexQuery(userPrompt) && cloud != null) {
                    yield new RoutingSelection(cloud, local, "HYBRID mode routed complex reasoning task to " + cloud.displayName() + " with local fallback.");
                }
                yield new RoutingSelection(local, cloud, "HYBRID mode routed standard task to local Ollama first, with cloud fallback.");
            }
        };
    }

    public LLMResponse routeAndStream(List<ChatTurn> turns, String rawUserQuery, double temperature, Consumer<String> tokenCallback) throws IOException {
        turns = List.copyOf(turns);
        boolean privacySensitive = isPrivacySensitive(rawUserQuery)
                || turns.stream().anyMatch(turn -> isPrivacySensitive(turn.role()) || isPrivacySensitive(turn.content()));
        RoutingSelection selection = selectProviderForQuery(rawUserQuery, privacySensitive);
        LLMProvider primary = selection.primary();
        if (primary == null) {
            throw new IOException("No AI provider registered for mode " + currentMode);
        }

        AtomicBoolean emittedAnyToken = new AtomicBoolean(false);
        Consumer<String> trackedCallback = tokenCallback == null ? null : tok -> {
            if (tok != null && !tok.isEmpty()) {
                emittedAnyToken.set(true);
                tokenCallback.accept(tok);
            }
        };

        try {
            return trackedCallback != null
                    ? primary.streamGenerate(turns, temperature, trackedCallback)
                    : primary.generate(turns, temperature);
        } catch (IOException primaryEx) {
            LLMProvider fallback = selection.fallback();
            boolean fallbackPermitted = fallback != null
                    && (fallback.isLocal() || (!privacySensitive
                    && (currentMode == AIMode.CLOUD || (currentMode == AIMode.HYBRID && allowCloudInHybrid))));

            if (fallbackPermitted) {
                log.warn("Primary provider '{}' failed ({}); falling back to '{}'",
                        primary.displayName(), primaryEx.getMessage(), fallback.displayName());
                if (emittedAnyToken.get() && tokenCallback != null) {
                    tokenCallback.accept("\n\n[Stream interrupted — falling back to " + fallback.displayName() + "]\n");
                }
                try {
                    return tokenCallback != null
                            ? fallback.streamGenerate(turns, temperature, tokenCallback)
                            : fallback.generate(turns, temperature);
                } catch (IOException fallbackEx) {
                    throw new IOException(
                            explainProviderFailure(primary, primaryEx)
                                    + " | Fallback (" + fallback.displayName() + ") also unavailable: " + fallbackEx.getMessage(),
                            fallbackEx
                    );
                }
            }
            throw new IOException(explainProviderFailure(primary, primaryEx), primaryEx);
        }
    }

    public boolean isPrivacySensitive(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String kw : PRIVACY_SENSITIVE_KEYWORDS) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return SENSITIVE_PAYLOAD_REGEX.matcher(text).find();
    }

    public boolean isComplexQuery(String text) {
        if (text == null) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return text.length() > 350
                || lower.contains("architect")
                || lower.contains("analyze in depth")
                || lower.contains("multi-step")
                || lower.contains("refactor")
                || lower.contains("analisis mendalam")
                || lower.contains("bandingkan secara detail");
    }

    public String activeProviderSummary() {
        LLMProvider local = localProvider();
        LLMProvider cloud = cloudProvider();
        return switch (currentMode) {
            case LOCAL -> (local != null ? local.displayName() + " • " + local.currentModel() : "Local Unconfigured");
            case CLOUD -> (cloud != null ? cloud.displayName() + " • " + cloud.currentModel() : "Cloud Unconfigured");
            case HYBRID -> "Hybrid (" + (local != null ? local.currentModel() : "none")
                    + (allowCloudInHybrid && cloud != null
                    ? " + " + cloud.displayName() + " [" + cloud.currentModel() + "]"
                    : " • Local-Only Privacy") + ")";
        };
    }

    public ProviderHealth checkLocalHealth() {
        LLMProvider local = localProvider();
        return local != null ? local.checkHealth()
                : new ProviderHealth(false, "ollama-local", "Ollama", "none", "Not registered", List.of());
    }

    public ProviderHealth checkCloudHealth() {
        LLMProvider cloud = cloudProvider();
        return cloud != null ? cloud.checkHealth()
                : new ProviderHealth(false, "cloud", "Cloud AI", "none", "Not registered", List.of());
    }

    private String explainProviderFailure(LLMProvider provider, IOException ex) {
        if (provider.isLocal()) {
            return "Local inference via Ollama is currently unavailable at " + provider.baseUrl()
                    + ". Start Ollama (`ollama serve`) or switch to Cloud AI mode (Ollama Cloud / OpenAI-compatible) after configuring credentials. ("
                    + ex.getMessage() + ")";
        }
        return "Cloud AI provider (" + provider.displayName() + ") is unavailable: " + ex.getMessage();
    }
}
