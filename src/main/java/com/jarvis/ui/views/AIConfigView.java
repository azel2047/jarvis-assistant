package com.jarvis.ui.views;

import com.jarvis.core.JarvisCore;
import com.jarvis.model.AIMode;
import com.jarvis.ui.JarvisAsync;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import com.jarvis.ai.OllamaCloudProvider;
import javafx.scene.control.Spinner;
import javafx.scene.control.ProgressIndicator;

import java.sql.SQLException;

/**
 * SCREEN 8 — AI CONFIGURATION
 * Local Ollama configuration & installed model discovery, OpenAI-compatible Cloud provider configuration
 * with AES-256-GCM SecretManager credential storage, Hybrid routing privacy policy, and live provider testing.
 */
public class AIConfigView extends BorderPane {

    private final JarvisCore core;
    private final TextField ollamaUrlField;
    private final ComboBox<String> ollamaModelBox;
    private final TextField cloudNameField;
    private final TextField cloudUrlField;
    private final TextField cloudModelField;
    private final PasswordField cloudApiKeyField;
    private final ComboBox<AIMode> routingModeBox;
    private final CheckBox allowCloudInHybridCheck;
    private final TextArea diagnosticOutput;

    public AIConfigView(JarvisCore core) {
        this.core = core;
        setPadding(new Insets(18));

        Label header = new Label("AI CORE & HYBRID ROUTING CONFIGURATION");
        header.getStyleClass().add("screen-title");
        Label sub = new Label("Configure local Ollama models, OpenAI-compatible cloud providers, encrypted API keys, and hybrid privacy routing");
        sub.getStyleClass().add("screen-subtitle");
        VBox topBox = new VBox(2, header, sub);
        BorderPane.setMargin(topBox, new Insets(0, 0, 14, 0));
        setTop(topBox);

        // 1. Local Ollama Panel
        this.ollamaUrlField = new TextField(core.ollamaProvider().baseUrl());
        this.ollamaModelBox = new ComboBox<>();
        ollamaModelBox.setEditable(true);
        ollamaModelBox.getItems().addAll("llama3.2:latest", "qwen2.5:7b", "mistral:latest", "gemma2:latest");
        ollamaModelBox.setValue(core.ollamaProvider().currentModel());
        ollamaModelBox.setMaxWidth(Double.MAX_VALUE);

        Button btnRefreshOllamaModels = new Button("Discover Installed Models");
        btnRefreshOllamaModels.setOnAction(e -> discoverOllamaModels());

        Button btnTestOllama = new Button("Test Ollama Connection");
        btnTestOllama.setOnAction(e -> testOllama());

        Button btnSaveOllama = new Button("Save Local Config");
        btnSaveOllama.getStyleClass().add("primary-button");
        btnSaveOllama.setOnAction(e -> saveLocalConfig());

        VBox localCard = new VBox(10,
                new Label("LOCAL AI RUNTIME (OLLAMA)"),
                new Label("Ollama REST Base URL"), ollamaUrlField,
                new Label("Selected Local Model"), ollamaModelBox,
                new HBox(8, btnRefreshOllamaModels, btnTestOllama),
                btnSaveOllama
        );
        localCard.getStyleClass().add("surface-panel");
        HBox.setHgrow(localCard, Priority.ALWAYS);

        // 2. Cloud Provider Panel
        this.cloudNameField = new TextField("");
        this.cloudUrlField = new TextField("");
        this.cloudModelField = new TextField("");
        this.cloudApiKeyField = new PasswordField();
        cloudApiKeyField.setId("cloudApiKeyField");
        cloudApiKeyField.setPromptText(core.cloudProvider().isApiKeyConfigured()
                ? "Encrypted API key stored in SecretManager (enter new to replace)"
                : "Enter API key (encrypted via AES-256-GCM SecretManager)");

        Button btnTestCloud = new Button("Test Cloud Provider");
        btnTestCloud.setOnAction(e -> testCloud());

        Button btnSaveCloud = new Button("Save Cloud Config & Encrypt Key");
        btnSaveCloud.setId("btnSaveCloudConfig");
        btnSaveCloud.getStyleClass().add("primary-button");
        btnSaveCloud.setOnAction(e -> saveCloudConfig());

        VBox cloudCard = new VBox(10,
                new Label("CLOUD AI PROVIDER (OPENAI-COMPATIBLE)"),
                new Label("Provider Display Name"), cloudNameField,
                new Label("API Base URL (e.g., https://api.openai.com/v1 or OpenRouter)"), cloudUrlField,
                new Label("Model Name"), cloudModelField,
                new Label("API Key (Never stored in plaintext)"), cloudApiKeyField,
                new HBox(8, btnTestCloud, btnSaveCloud)
        );
        cloudCard.getStyleClass().add("surface-panel");
        HBox.setHgrow(cloudCard, Priority.ALWAYS);

        HBox cardsRow = new HBox(16, localCard, cloudCard);

        // 3. Hybrid Routing & Diagnostic Console
        this.routingModeBox = new ComboBox<>(FXCollections.observableArrayList(AIMode.values()));
        routingModeBox.setValue(core.aiRegistry().currentMode());

        this.allowCloudInHybridCheck = new CheckBox("Permit Cloud AI in HYBRID mode for non-private complex tasks");
        allowCloudInHybridCheck.setSelected(core.aiRegistry().isAllowCloudInHybrid());

        this.diagnosticOutput = new TextArea();
        diagnosticOutput.setEditable(false);
        diagnosticOutput.setWrapText(true);
        diagnosticOutput.setPrefRowCount(6);
        diagnosticOutput.setText("Active AI Routing: " + core.aiRegistry().activeProviderSummary());

        Button btnApplyRouting = new Button("Apply Routing Policy");
        btnApplyRouting.getStyleClass().add("primary-button");
        btnApplyRouting.setOnAction(e -> {
            core.aiRegistry().setCurrentMode(routingModeBox.getValue());
            core.aiRegistry().setAllowCloudInHybrid(allowCloudInHybridCheck.isSelected());
            core.config().setProperty("jarvis.ai.mode", routingModeBox.getValue().name());
            core.config().setProperty("jarvis.ai.hybrid.allowCloud", String.valueOf(allowCloudInHybridCheck.isSelected()));
            core.config().saveUserConfig();
            diagnosticOutput.setText("Applied routing policy: Mode=" + routingModeBox.getValue()
                    + " | Active summary: " + core.aiRegistry().activeProviderSummary());
        });

        VBox bottomBox = new VBox(10,
                new Label("HYBRID AI ROUTING & PRIVACY POLICY"),
                new HBox(14, new Label("Operating Mode:"), routingModeBox, allowCloudInHybridCheck, btnApplyRouting),
                new Label("PROVIDER HEALTH & DIAGNOSTICS"),
                diagnosticOutput
        );
        bottomBox.getStyleClass().add("surface-panel");

        VBox layout = new VBox(16, cardsRow, buildOllamaCloudCard(), bottomBox);
        setCenter(layout);
    }

    private void discoverOllamaModels() {
        core.ollamaProvider().setBaseUrl(ollamaUrlField.getText());
        JarvisAsync.run(
                () -> core.ollamaProvider().checkHealth(),
                health -> {
                    if (health.online() && !health.availableModels().isEmpty()) {
                        ollamaModelBox.setItems(FXCollections.observableArrayList(health.availableModels()));
                        ollamaModelBox.setValue(health.availableModels().get(0));
                    }
                    diagnosticOutput.setText("[OLLAMA DISCOVERY] " + health.statusMessage());
                },
                err -> diagnosticOutput.setText("[OLLAMA ERROR] " + err.getMessage())
        );
    }

    private void testOllama() {
        core.ollamaProvider().setBaseUrl(ollamaUrlField.getText());
        core.ollamaProvider().setCurrentModel(ollamaModelBox.getEditor().getText());
        JarvisAsync.run(
                () -> core.ollamaProvider().checkHealth(),
                h -> diagnosticOutput.setText("[OLLAMA HEALTH] Online=" + h.online() + " | " + h.statusMessage()),
                err -> diagnosticOutput.setText("[OLLAMA ERROR] " + err.getMessage())
        );
    }

    private void saveLocalConfig() {
        String url = ollamaUrlField.getText().trim();
        String model = ollamaModelBox.getValue() != null ? ollamaModelBox.getValue() : ollamaModelBox.getEditor().getText();
        core.ollamaProvider().setBaseUrl(url);
        core.ollamaProvider().setCurrentModel(model);
        core.config().setProperty("jarvis.ai.ollama.baseUrl", url);
        core.config().setProperty("jarvis.ai.ollama.model", model);
        core.config().saveUserConfig();
        try {
            core.settingsDao().upsertProviderConfig(
                    "ollama-local", "Ollama Local Runtime", "OLLAMA", url, model, "qwen2.5vl:7b", "nomic-embed-text", null, true, 60
            );
        } catch (SQLException ignored) {
        }
        diagnosticOutput.setText("Saved local Ollama configuration (" + url + " • " + model + ").");
    }

    private void saveCloudConfig() {
        String name = cloudNameField.getText().trim();
        String url = cloudUrlField.getText().trim();
        String model = cloudModelField.getText().trim();
        String rawKey = cloudApiKeyField.getText();

        if (rawKey != null && !rawKey.isBlank()) {
            core.secretManager().storeSecret(core.cloudProvider().secretKeyRef(), rawKey);
            cloudApiKeyField.clear();
            cloudApiKeyField.setPromptText("Encrypted API key updated in SecretManager");
        }

        core.cloudProvider().setDisplayName(name);
        core.cloudProvider().setBaseUrl(url);
        core.cloudProvider().setCurrentModel(model);
        core.aiRegistry().setActiveCloudProviderId("cloud-openai");
        core.config().setProperty("jarvis.ai.cloud.providerName", name);
        core.config().setProperty("jarvis.ai.cloud.baseUrl", url);
        core.config().setProperty("jarvis.ai.cloud.model", model);
        core.config().setProperty("jarvis.ai.cloud.activeProvider", "cloud-openai");
        if (core.cloudProvider().isApiKeyConfigured()) {
            core.aiRegistry().setAllowCloudInHybrid(true);
            allowCloudInHybridCheck.setSelected(true);
            core.config().setProperty("jarvis.ai.hybrid.allowCloud", "true");
        }
        core.config().saveUserConfig();
        try {
            core.settingsDao().upsertProviderConfig(
                    "cloud-openai", name, "OPENAI_COMPATIBLE", url, model, model, "text-embedding-3-small",
                    core.cloudProvider().secretKeyRef(), true, 60
            );
        } catch (SQLException ignored) {
        }
        core.setAssistantState(core.assistantState());
        diagnosticOutput.setText("Saved & activated Cloud AI (" + name + " • " + model + "). API key encrypted via SecretManager.");
    }

    private void testCloud() {
        saveCloudConfig();
        JarvisAsync.run(
                () -> core.cloudProvider().checkHealth(),
                h -> diagnosticOutput.setText("[CLOUD HEALTH] Online=" + h.online() + " | " + h.statusMessage()),
                err -> diagnosticOutput.setText("[CLOUD ERROR] " + core.secretManager().redact(err.getMessage()))
        );
    }

    private VBox buildOllamaCloudCard() {
        OllamaCloudProvider oc = core.ollamaCloudProvider();
        TextField url = new TextField(oc.baseUrl());
        ComboBox<String> models = new ComboBox<>(FXCollections.observableArrayList(oc.knownCloudModels()));
        models.setEditable(true);
        models.setValue(oc.currentModel());
        PasswordField key = new PasswordField();
        key.setId("ollamaCloudApiKeyField");
        key.setPromptText(oc.isApiKeyConfigured()
                ? "API key stored securely (enter new to replace)" : "Paste your Ollama Cloud API key");
        Spinner<Integer> timeout = new Spinner<>(5, 300, oc.timeoutSeconds(), 5);
        Label storage = new Label("Credential storage: " + core.secretManager().activeStorageBackendDescription());
        storage.setWrapText(true);
        Label status = new Label(oc.isApiKeyConfigured() ? "Key configured" : "No key configured");
        status.getStyleClass().add(oc.isApiKeyConfigured() ? "badge-online" : "badge-danger");
        ProgressIndicator busy = new ProgressIndicator();
        busy.setPrefSize(18, 18);
        busy.setVisible(false);

        ComboBox<String> active = new ComboBox<>(FXCollections.observableArrayList("ollama-cloud", "cloud-openai"));
        active.setValue(core.aiRegistry().activeCloudProviderId());

        Runnable save = () -> {
            String raw = key.getText();
            if (raw != null && !raw.isBlank()) {
                core.secretManager().storeSecret(OllamaCloudProvider.SECRET_KEY_REF, raw.trim());
                key.clear();
                key.setPromptText("API key stored securely (enter new to replace)");
            }
            String m = models.getEditor().getText();
            oc.setBaseUrl(url.getText().trim());
            oc.setCurrentModel(m);
            oc.setTimeoutSeconds(timeout.getValue());
            core.config().setProperty("jarvis.ai.ollamacloud.baseUrl", url.getText().trim());
            core.config().setProperty("jarvis.ai.ollamacloud.model", m);
            core.config().setProperty("jarvis.ai.ollamacloud.timeoutSeconds", String.valueOf(timeout.getValue()));
            core.config().saveUserConfig();
            try {
                core.settingsDao().upsertProviderConfig("ollama-cloud", "Ollama Cloud", "OLLAMA_CLOUD",
                        url.getText().trim(), m, m, "nomic-embed-text", OllamaCloudProvider.SECRET_KEY_REF,
                        true, timeout.getValue());
            } catch (SQLException ignored) {
            }
        };

        Button btnSave = new Button("Save Ollama Cloud");
        btnSave.setId("btnSaveOllamaCloud");
        btnSave.getStyleClass().add("primary-button");
        btnSave.setOnAction(e -> {
            save.run();
            boolean hasKey = oc.isApiKeyConfigured();
            if (hasKey) {
                core.aiRegistry().setActiveCloudProviderId("ollama-cloud");
                core.aiRegistry().setAllowCloudInHybrid(true);
                allowCloudInHybridCheck.setSelected(true);
                active.setValue("ollama-cloud");
                core.config().setProperty("jarvis.ai.cloud.activeProvider", "ollama-cloud");
                core.config().setProperty("jarvis.ai.hybrid.allowCloud", "true");
                core.config().saveUserConfig();
            }
            core.setAssistantState(core.assistantState());
            status.getStyleClass().removeAll("badge-online", "badge-danger");
            status.getStyleClass().add(hasKey ? "badge-online" : "badge-danger");
            status.setText(hasKey ? "Key configured" : "No key configured");
            diagnosticOutput.setText("Saved Ollama Cloud configuration. Cloud routing enabled ("
                    + core.aiRegistry().activeProviderSummary() + "). Key is never displayed or logged.");
        });

        Button btnTest = new Button("Test Connection & Discover Models");
        btnTest.setId("btnTestOllamaCloud");
        btnTest.setOnAction(e -> {
            save.run();
            busy.setVisible(true);
            btnTest.setDisable(true);
            JarvisAsync.run(
                    oc::checkHealth,
                    h -> {
                        busy.setVisible(false);
                        btnTest.setDisable(false);
                        if (h.online() && !h.availableModels().isEmpty()) {
                            models.setItems(FXCollections.observableArrayList(h.availableModels()));
                        }
                        diagnosticOutput.setText("[OLLAMA CLOUD] Online=" + h.online() + " | "
                                + core.secretManager().redact(h.statusMessage()));
                    },
                    err -> {
                        busy.setVisible(false);
                        btnTest.setDisable(false);
                        diagnosticOutput.setText("[OLLAMA CLOUD ERROR] " + core.secretManager().redact(err.getMessage()));
                    });
        });

        active.setOnAction(e -> {
            core.aiRegistry().setActiveCloudProviderId(active.getValue());
            core.config().setProperty("jarvis.ai.cloud.activeProvider", active.getValue());
            core.config().saveUserConfig();
            core.setAssistantState(core.assistantState());
            diagnosticOutput.setText("Active cloud provider: " + core.aiRegistry().activeProviderSummary());
        });

        VBox card = new VBox(10,
                new Label("OLLAMA CLOUD (https://ollama.com/v1 • BEARER KEY)"),
                new Label("API Base URL"), url,
                new Label("Model"), models,
                new Label("API Key (never displayed)"), key,
                new HBox(8, new Label("Timeout (s):"), timeout),
                storage,
                new HBox(10, btnSave, btnTest, busy, status),
                new HBox(10, new Label("Active cloud provider:"), active));
        card.getStyleClass().add("surface-panel");
        return card;
    }
}
