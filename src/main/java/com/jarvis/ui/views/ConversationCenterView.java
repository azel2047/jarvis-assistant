package com.jarvis.ui.views;

import com.jarvis.core.JarvisCore;
import com.jarvis.model.Conversation;
import com.jarvis.model.Message;
import com.jarvis.ui.JarvisAsync;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * SCREEN 2 — CONVERSATION CENTER
 * Full multi-session conversation manager with search, creation, deletion, timestamps,
 * tool execution badges, summarization, and streaming responses.
 */
public class ConversationCenterView extends BorderPane {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JarvisCore core;
    private final ListView<Conversation> conversationListView;
    private final TextField searchField;
    private final TextArea transcriptArea;
    private final TextField messageInput;
    private final Label activeSessionLabel;

    public ConversationCenterView(JarvisCore core) {
        this.core = core;
        setPadding(new Insets(18));

        Label header = new Label("CONVERSATION CENTER");
        header.getStyleClass().add("screen-title");
        Label sub = new Label("Persistent PostgreSQL multi-turn session archive, search, and streaming execution trace");
        sub.getStyleClass().add("screen-subtitle");
        VBox titleBox = new VBox(2, header, sub);
        BorderPane.setMargin(titleBox, new Insets(0, 0, 14, 0));
        setTop(titleBox);

        // Left sidebar: search, new, delete, session list
        this.searchField = new TextField();
        searchField.setId("convSearchField");
        searchField.setPromptText("Search conversations...");
        searchField.textProperty().addListener((obs, oldV, newV) -> reloadConversations(newV));

        Button btnNew = new Button("+ New");
        btnNew.setId("btnNewConversation");
        btnNew.getStyleClass().add("primary-button");
        btnNew.setOnAction(e -> createNewSession());

        Button btnDelete = new Button("Delete");
        btnDelete.setId("btnDeleteConversation");
        btnDelete.getStyleClass().add("danger-button");
        btnDelete.setOnAction(e -> deleteSelectedSession());

        HBox actionRow = new HBox(8, btnNew, btnDelete);

        this.conversationListView = new ListView<>();
        conversationListView.setId("conversationListView");
        VBox.setVgrow(conversationListView, Priority.ALWAYS);
        conversationListView.getSelectionModel().selectedItemProperty().addListener((obs, oldC, newC) -> {
            if (newC != null) {
                core.setActiveConversation(newC);
                loadTranscript(newC);
            }
        });

        VBox leftSidebar = new VBox(10, new Label("SESSIONS"), searchField, actionRow, conversationListView);
        leftSidebar.getStyleClass().add("surface-panel");
        leftSidebar.setPrefWidth(290);

        // Center transcript & streaming input
        this.activeSessionLabel = new Label("SESSION TRANSCRIPT");
        activeSessionLabel.getStyleClass().add("section-header");

        Button btnSummarize = new Button("Summarize to Memory");
        btnSummarize.setOnAction(e -> summarizeCurrent());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox transcriptHeader = new HBox(10, activeSessionLabel, spacer, btnSummarize);
        transcriptHeader.setAlignment(Pos.CENTER_LEFT);

        this.transcriptArea = new TextArea();
        transcriptArea.setId("convTranscriptArea");
        transcriptArea.setEditable(false);
        transcriptArea.setWrapText(true);
        VBox.setVgrow(transcriptArea, Priority.ALWAYS);

        this.messageInput = new TextField();
        messageInput.setId("convMessageInput");
        messageInput.setPromptText("Send message in selected conversation...");
        messageInput.setOnAction(e -> sendMessage());
        HBox.setHgrow(messageInput, Priority.ALWAYS);

        Button btnSend = new Button("Send");
        btnSend.setId("btnConvSend");
        btnSend.getStyleClass().add("primary-button");
        btnSend.setOnAction(e -> sendMessage());

        Button btnStop = new Button("Stop");
        btnStop.setId("btnConvStop");
        btnStop.setOnAction(e -> core.cancelActiveTask());
        HBox sendBar = new HBox(10, messageInput, btnSend, btnStop);

        VBox centerBox = new VBox(10, transcriptHeader, transcriptArea, sendBar);
        centerBox.getStyleClass().add("surface-panel");
        BorderPane.setMargin(centerBox, new Insets(0, 0, 0, 14));

        setLeft(leftSidebar);
        setCenter(centerBox);

        reloadConversations("");
    }

    public final void reloadConversations(String query) {
        JarvisAsync.run(
                () -> (query == null || query.isBlank())
                        ? core.conversationService().listConversations(core.activeUserId())
                        : core.conversationService().searchConversations(core.activeUserId(), query),
                list -> {
                    conversationListView.setItems(FXCollections.observableArrayList(list));
                    if (!list.isEmpty()) {
                        conversationListView.getSelectionModel().select(0);
                    }
                },
                null
        );
    }

    private void createNewSession() {
        Conversation created = core.conversationService().startNewConversation(
                core.activeUserId(), "New Session", core.aiRegistry().currentMode(),
                core.ollamaProvider().displayName(), core.ollamaProvider().currentModel()
        );
        core.setActiveConversation(created);
        reloadConversations("");
    }

    private void deleteSelectedSession() {
        Conversation selected = conversationListView.getSelectionModel().getSelectedItem();
        if (selected == null) {
            return;
        }
        core.conversationService().deleteConversation(selected.id());
        transcriptArea.clear();
        reloadConversations(searchField.getText());
    }

    private void summarizeCurrent() {
        Conversation selected = conversationListView.getSelectionModel().getSelectedItem();
        if (selected == null) {
            return;
        }
        JarvisAsync.run(
                () -> core.conversationService().summarizeAndStoreConversation(core.activeUserId(), selected.id()),
                opt -> transcriptArea.appendText("\n[SUMMARY SAVED TO MEMORY] " + opt.orElse("Add at least 2 messages to summarize.") + "\n"),
                err -> transcriptArea.appendText("\n[SUMMARY ERROR] " + err.getMessage() + "\n")
        );
    }

    private void sendMessage() {
        String text = messageInput.getText();
        if (text == null || text.isBlank()) {
            return;
        }
        messageInput.clear();
        transcriptArea.appendText("\n[USER] " + text + "\n[ASSISTANT] ");
        StringBuilder streamed = new StringBuilder();
        JarvisAsync.run(
                () -> core.processUserMessage(text, false, tok -> JarvisAsync.ui(() -> {
                    streamed.append(tok);
                    transcriptArea.appendText(tok);
                })),
                res -> {
                    if (streamed.isEmpty()) {
                        transcriptArea.appendText(res.responseText());
                    }
                    transcriptArea.appendText("\n");
                    loadTranscript(core.ensureActiveConversation());
                },
                err -> transcriptArea.appendText("\n[ERROR] " + err.getMessage() + "\n")
        );
    }

    private void loadTranscript(Conversation conv) {
        activeSessionLabel.setText("SESSION #" + conv.id() + " — " + conv.title());
        List<Message> msgs = core.conversationService().getMessages(conv.id());
        StringBuilder sb = new StringBuilder();
        for (Message m : msgs) {
            String ts = m.createdAt() != null ? TS_FMT.format(m.createdAt()) : "";
            if ("TOOL".equalsIgnoreCase(m.role())) {
                sb.append("  [").append(ts).append("] ⚙ TOOL EXECUTION: ")
                        .append(m.toolName()).append(" (").append(m.toolStatus()).append(") -> ")
                        .append(m.content()).append("\n\n");
            } else {
                String meta = m.modelUsed() != null ? " • " + m.providerUsed() + "/" + m.modelUsed() : "";
                sb.append("[").append(ts).append(" • ").append(m.role()).append(meta).append("]\n")
                        .append(m.content()).append("\n\n");
            }
        }
        transcriptArea.setText(sb.toString());
        transcriptArea.positionCaret(sb.length());
    }
}
