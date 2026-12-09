package com.jarvis.ui.views;

import com.jarvis.core.JarvisCore;
import com.jarvis.model.MemoryCategory;
import com.jarvis.model.MemoryItem;
import com.jarvis.ui.JarvisAsync;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.List;

/**
 * SCREEN 3 — MEMORY CENTER
 * Inspect, search, add, edit, and delete PostgreSQL long-term memories with category filtering,
 * privacy enable/disable toggle, and retention settings.
 */
public class MemoryCenterView extends BorderPane {

    private final JarvisCore core;
    private final TableView<MemoryItem> memoryTable;
    private final ComboBox<String> categoryFilter;
    private final TextField searchInput;
    private final ComboBox<MemoryCategory> editCategory;
    private final TextField editKey;
    private final TextArea editContent;
    private final Spinner<Integer> editImportance;
    private final Label statusBanner;
    private Long selectedMemoryId = null;

    public MemoryCenterView(JarvisCore core) {
        this.core = core;
        setPadding(new Insets(18));

        Label header = new Label("PERSONAL MEMORY CENTER");
        header.getStyleClass().add("screen-title");
        Label sub = new Label("PostgreSQL semantic & structured operator memory with deduplication and secret protection");
        sub.getStyleClass().add("screen-subtitle");

        CheckBox enableMemoryCheck = new CheckBox("Memory Engine Enabled");
        enableMemoryCheck.setSelected(core.memoryService().isMemoryEnabled());
        enableMemoryCheck.setOnAction(e -> {
            core.memoryService().setMemoryEnabled(enableMemoryCheck.isSelected());
            core.config().setProperty("jarvis.memory.enabled", String.valueOf(enableMemoryCheck.isSelected()));
            core.config().saveUserConfig();
        });

        Spinner<Integer> retentionSpinner = new Spinner<>(7, 3650, core.memoryService().getRetentionDays(), 30);
        retentionSpinner.setPrefWidth(95);
        Button btnApplyRetention = new Button("Apply Retention (Days)");
        btnApplyRetention.setOnAction(e -> {
            core.memoryService().setRetentionDays(retentionSpinner.getValue());
            core.config().setProperty("jarvis.memory.retentionDays", String.valueOf(retentionSpinner.getValue()));
            core.config().saveUserConfig();
            setStatus("Updated memory retention policy to " + retentionSpinner.getValue() + " days.");
        });

        HBox policyBar = new HBox(14, enableMemoryCheck, new Label("Retention:"), retentionSpinner, btnApplyRetention);
        policyBar.setAlignment(Pos.CENTER_LEFT);

        VBox topBox = new VBox(6, header, sub, policyBar);
        BorderPane.setMargin(topBox, new Insets(0, 0, 12, 0));
        setTop(topBox);

        // Filter & Search bar
        this.categoryFilter = new ComboBox<>();
        categoryFilter.getItems().add("ALL CATEGORIES");
        for (MemoryCategory c : MemoryCategory.values()) {
            categoryFilter.getItems().add(c.name());
        }
        categoryFilter.setValue("ALL CATEGORIES");
        categoryFilter.setOnAction(e -> refreshMemories());

        this.searchInput = new TextField();
        searchInput.setId("memorySearchField");
        searchInput.setPromptText("Semantic or keyword search...");
        HBox.setHgrow(searchInput, Priority.ALWAYS);
        searchInput.setOnAction(e -> runSearch());

        Button btnSearch = new Button("Search");
        btnSearch.setOnAction(e -> runSearch());

        Button btnReload = new Button("Reset");
        btnReload.setOnAction(e -> {
            searchInput.clear();
            categoryFilter.setValue("ALL CATEGORIES");
            refreshMemories();
        });

        HBox filterBar = new HBox(8, categoryFilter, searchInput, btnSearch, btnReload);

        // Table
        this.memoryTable = new TableView<>();
        memoryTable.setId("memoryTable");
        TableColumn<MemoryItem, String> colCat = new TableColumn<>("Category");
        colCat.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().category().name()));
        colCat.setPrefWidth(155);

        TableColumn<MemoryItem, String> colKey = new TableColumn<>("Key");
        colKey.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().memoryKey()));
        colKey.setPrefWidth(160);

        TableColumn<MemoryItem, String> colVal = new TableColumn<>("Content");
        colVal.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().content()));
        colVal.setPrefWidth(340);

        TableColumn<MemoryItem, Number> colImp = new TableColumn<>("Priority");
        colImp.setCellValueFactory(c -> new SimpleIntegerProperty(c.getValue().importance()));
        colImp.setPrefWidth(70);

        memoryTable.getColumns().addAll(List.of(colCat, colKey, colVal, colImp));
        VBox.setVgrow(memoryTable, Priority.ALWAYS);

        VBox centerBox = new VBox(10, filterBar, memoryTable);
        centerBox.getStyleClass().add("surface-panel");
        setCenter(centerBox);

        // Right Editor Panel
        this.editCategory = new ComboBox<>(FXCollections.observableArrayList(MemoryCategory.values()));
        editCategory.setValue(MemoryCategory.USER_PREFERENCE);
        editCategory.setMaxWidth(Double.MAX_VALUE);

        this.editKey = new TextField();
        editKey.setId("memoryKeyField");
        editKey.setPromptText("Memory key (e.g., preferred_db)");

        this.editContent = new TextArea();
        editContent.setId("memoryContentField");
        editContent.setPromptText("Memory fact or note...");
        editContent.setWrapText(true);
        editContent.setPrefRowCount(5);

        this.editImportance = new Spinner<>(1, 10, 7);

        memoryTable.getSelectionModel().selectedItemProperty().addListener((obs, oldM, newM) -> {
            if (newM != null) {
                selectedMemoryId = newM.id();
                editCategory.setValue(newM.category());
                editKey.setText(newM.memoryKey());
                editContent.setText(newM.content());
                editImportance.getValueFactory().setValue(newM.importance());
            }
        });

        Button btnSaveNew = new Button("Save / Upsert");
        btnSaveNew.setId("btnSaveMemory");
        btnSaveNew.getStyleClass().add("primary-button");
        btnSaveNew.setOnAction(e -> saveNewOrUpsert());

        Button btnUpdateSelected = new Button("Update Selected");
        btnUpdateSelected.setOnAction(e -> updateSelected());

        Button btnDelete = new Button("Delete Selected");
        btnDelete.setId("btnDeleteMemory");
        btnDelete.getStyleClass().add("danger-button");
        btnDelete.setOnAction(e -> deleteSelected());

        this.statusBanner = new Label("Ready");
        statusBanner.getStyleClass().add("muted-label");
        statusBanner.setWrapText(true);

        VBox editorPanel = new VBox(10,
                new Label("INSPECT / EDIT MEMORY"),
                new Label("Category"), editCategory,
                new Label("Key"), editKey,
                new Label("Content"), editContent,
                new Label("Importance (1-10)"), editImportance,
                new HBox(8, btnSaveNew, btnUpdateSelected),
                btnDelete,
                statusBanner
        );
        editorPanel.getStyleClass().add("surface-panel");
        editorPanel.setPrefWidth(320);
        BorderPane.setMargin(editorPanel, new Insets(0, 0, 0, 14));
        setRight(editorPanel);

        refreshMemories();
    }

    public final void refreshMemories() {
        String catVal = categoryFilter.getValue();
        MemoryCategory filter = (catVal == null || "ALL CATEGORIES".equals(catVal))
                ? null : MemoryCategory.valueOf(catVal);
        JarvisAsync.run(
                () -> core.memoryService().listMemories(core.activeUserId(), filter),
                items -> memoryTable.setItems(FXCollections.observableArrayList(items)),
                err -> setStatus("Error loading memories: " + err.getMessage())
        );
    }

    private void runSearch() {
        String q = searchInput.getText();
        JarvisAsync.run(
                () -> core.memoryService().searchMemories(core.activeUserId(), q),
                items -> {
                    memoryTable.setItems(FXCollections.observableArrayList(items));
                    setStatus("Found " + items.size() + " matching memory records.");
                },
                err -> setStatus("Search failed: " + err.getMessage())
        );
    }

    private void saveNewOrUpsert() {
        String key = editKey.getText();
        String content = editContent.getText();
        if (content == null || content.isBlank()) {
            setStatus("Memory content must not be empty.");
            return;
        }
        var saved = core.memoryService().saveMemory(
                core.activeUserId(), editCategory.getValue(), key, content, editImportance.getValue(), "MEMORY_CENTER"
        );
        if (saved.isPresent()) {
            setStatus("Saved memory: " + saved.get().memoryKey());
            refreshMemories();
        } else {
            setStatus("Memory rejected (either Memory Engine is disabled or sensitive secret detected).");
        }
    }

    private void updateSelected() {
        if (selectedMemoryId == null) {
            setStatus("Select a memory row first.");
            return;
        }
        try {
            core.memoryService().updateMemory(
                    selectedMemoryId, editCategory.getValue(), editKey.getText(), editContent.getText(), editImportance.getValue()
            );
            setStatus("Updated memory #" + selectedMemoryId);
            refreshMemories();
        } catch (Exception e) {
            setStatus("Update rejected: " + e.getMessage());
        }
    }

    private void deleteSelected() {
        if (selectedMemoryId == null) {
            return;
        }
        core.memoryService().deleteMemory(selectedMemoryId);
        selectedMemoryId = null;
        editKey.clear();
        editContent.clear();
        setStatus("Memory deleted.");
        refreshMemories();
    }

    private void setStatus(String msg) {
        statusBanner.setText(msg);
    }
}
