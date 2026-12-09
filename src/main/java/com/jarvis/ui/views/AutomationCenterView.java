package com.jarvis.ui.views;

import com.jarvis.automation.WorkflowStep;
import com.jarvis.core.JarvisCore;
import com.jarvis.model.Workflow;
import com.jarvis.model.Workflow.WorkflowExecution;
import com.jarvis.security.RiskLevel;
import com.jarvis.ui.JarvisAsync;
import com.jarvis.util.JsonUtil;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;

/**
 * SCREEN 5 — AUTOMATION CENTER
 * Multi-step workflow library, workflow creation with steps/schedules/permissions,
 * live execution, mid-flight cancellation, and verified execution history logs.
 */
public class AutomationCenterView extends BorderPane {

    private final JarvisCore core;
    private final ListView<Workflow> workflowList;
    private final ListView<String> historyList;
    private final TextArea executionLogView;
    private volatile Long activeExecutionId = null;

    public AutomationCenterView(JarvisCore core) {
        this.core = core;
        setPadding(new Insets(18));

        Label header = new Label("AUTOMATION & WORKFLOW ENGINE");
        header.getStyleClass().add("screen-title");
        Label sub = new Label("Sequential & conditional multi-step desktop workflows, schedules, approval gates, and verified logs");
        sub.getStyleClass().add("screen-subtitle");
        VBox topBox = new VBox(2, header, sub);
        BorderPane.setMargin(topBox, new Insets(0, 0, 12, 0));
        setTop(topBox);

        // Left: Workflow Library
        this.workflowList = new ListView<>();
        workflowList.setId("workflowListView");
        workflowList.setCellFactory(lv -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(Workflow item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                } else {
                    String sched = (item.scheduleCron() == null || item.scheduleCron().isBlank()) ? "Manual" : item.scheduleCron();
                    setText(item.name() + " (" + item.steps().size() + " steps • " + sched + ")");
                }
            }
        });
        VBox.setVgrow(workflowList, Priority.ALWAYS);

        this.historyList = new ListView<>();
        historyList.setPrefHeight(165);

        this.executionLogView = new TextArea();
        executionLogView.setEditable(false);
        executionLogView.setWrapText(true);
        VBox.setVgrow(executionLogView, Priority.ALWAYS);

        Button btnRun = new Button("Execute Workflow");
        btnRun.setId("btnExecuteWorkflow");
        btnRun.getStyleClass().add("primary-button");
        btnRun.setOnAction(e -> executeSelectedWorkflow());

        Button btnCancel = new Button("Cancel Active");
        btnCancel.getStyleClass().add("danger-button");
        btnCancel.setOnAction(e -> {
            if (activeExecutionId != null) {
                core.automation().cancelExecution(activeExecutionId);
                executionLogView.appendText("\n[SIGNAL] Sent cancellation signal to execution #" + activeExecutionId + "\n");
            }
        });

        Button btnDelete = new Button("Delete");
        btnDelete.setOnAction(e -> {
            Workflow sel = workflowList.getSelectionModel().getSelectedItem();
            if (sel != null) {
                core.automation().workflows().deleteWorkflow(sel.id());
                refreshLibraryAndHistory();
            }
        });

        VBox leftPanel = new VBox(10,
                new Label("WORKFLOW LIBRARY"),
                workflowList,
                new HBox(8, btnRun, btnCancel, btnDelete)
        );
        leftPanel.getStyleClass().add("surface-panel");
        leftPanel.setPrefWidth(320);
        setLeft(leftPanel);

        VBox centerPanel = new VBox(10,
                new Label("RECENT EXECUTIONS & SCHEDULE STATUS"),
                historyList,
                new Label("VERIFIED STEP EXECUTION LOG"),
                executionLogView
        );
        centerPanel.getStyleClass().add("surface-panel");
        BorderPane.setMargin(centerPanel, new Insets(0, 14, 0, 14));
        setCenter(centerPanel);

        // Right: Create New Workflow Builder
        TextField wfName = new TextField();
        wfName.setPromptText("Workflow name");
        TextField wfTrigger = new TextField();
        wfTrigger.setPromptText("Voice trigger phrase");
        TextField wfSchedule = new TextField();
        wfSchedule.setPromptText("Schedule (e.g., DAILY@09:00 or EVERY_60M)");
        CheckBox wfApproval = new CheckBox("Require Operator Approval Gate");

        ComboBox<String> stepActionBox = new ComboBox<>(FXCollections.observableArrayList(
                core.automation().tasks().registeredActionTypes()
        ));
        stepActionBox.setValue("SYSTEM_SNAPSHOT");
        stepActionBox.setMaxWidth(Double.MAX_VALUE);

        TextField stepNameField = new TextField("Step 1");
        TextField stepParamsField = new TextField("{}");
        stepParamsField.setPromptText("JSON args e.g. {\"path\":\"~/Workspace\"}");
        ComboBox<String> stepCondition = new ComboBox<>(FXCollections.observableArrayList(
                "ALWAYS", "PREVIOUS_SUCCESS", "OS_EQUALS:LINUX", "OS_EQUALS:MACOS", "OS_EQUALS:WINDOWS"
        ));
        stepCondition.setValue("ALWAYS");

        List<WorkflowStep> stagedSteps = new ArrayList<>();
        ListView<String> stagedStepsView = new ListView<>();
        stagedStepsView.setPrefHeight(110);

        Button btnAddStep = new Button("+ Add Step");
        btnAddStep.setOnAction(e -> {
            int order = stagedSteps.size() + 1;
            WorkflowStep st = new WorkflowStep(
                    order,
                    stepNameField.getText().isBlank() ? "Step " + order : stepNameField.getText(),
                    stepActionBox.getValue(),
                    JsonUtil.toMap(stepParamsField.getText()),
                    stepCondition.getValue(),
                    1,
                    500,
                    wfApproval.isSelected(),
                    "APPROVED_SHELL".equals(stepActionBox.getValue()) ? RiskLevel.HIGH : RiskLevel.LOW
            );
            stagedSteps.add(st);
            stagedStepsView.getItems().add("#" + order + " " + st.actionType() + " (" + st.conditionExpr() + ")");
        });

        Button btnSaveWf = new Button("Save Workflow");
        btnSaveWf.getStyleClass().add("primary-button");
        btnSaveWf.setOnAction(e -> {
            if (wfName.getText().isBlank() || stagedSteps.isEmpty()) {
                executionLogView.setText("Enter a workflow name and add at least one step before saving.");
                return;
            }
            core.automation().workflows().saveWorkflow(
                    core.activeUserId(), wfName.getText().trim(), "Custom operator workflow",
                    wfTrigger.getText().trim(), wfSchedule.getText().trim(), true, wfApproval.isSelected(),
                    new ArrayList<>(stagedSteps)
            );
            stagedSteps.clear();
            stagedStepsView.getItems().clear();
            wfName.clear();
            wfTrigger.clear();
            wfSchedule.clear();
            refreshLibraryAndHistory();
        });

        VBox rightBuilder = new VBox(8,
                new Label("CREATE WORKFLOW"),
                wfName, wfTrigger, wfSchedule, wfApproval,
                new Label("ADD WORKFLOW STEP"),
                stepNameField, stepActionBox, stepParamsField, stepCondition,
                btnAddStep,
                stagedStepsView,
                btnSaveWf
        );
        rightBuilder.getStyleClass().add("surface-panel");
        rightBuilder.setPrefWidth(320);
        setRight(rightBuilder);

        refreshLibraryAndHistory();
    }

    public final void refreshLibraryAndHistory() {
        JarvisAsync.run(
                () -> new Bundle(
                        core.automation().workflows().listWorkflows(core.activeUserId()),
                        core.automation().history().listRecent(25)
                ),
                b -> {
                    workflowList.setItems(FXCollections.observableArrayList(b.workflows()));
                    if (!b.workflows().isEmpty()) {
                        workflowList.getSelectionModel().select(0);
                    }
                    List<String> histItems = b.executions().stream()
                            .map(ex -> "#" + ex.id() + " [WF " + ex.workflowId() + "] " + ex.status()
                                    + " (" + ex.stepsCompleted() + "/" + ex.totalSteps() + ") via " + ex.triggeredBy())
                            .toList();
                    historyList.setItems(FXCollections.observableArrayList(histItems));
                    if (!b.executions().isEmpty() && executionLogView.getText().isBlank()) {
                        executionLogView.setText(b.executions().get(0).executionLog());
                    }
                },
                null
        );
    }

    private void executeSelectedWorkflow() {
        Workflow selected = workflowList.getSelectionModel().getSelectedItem();
        if (selected == null) {
            return;
        }
        executionLogView.setText("Executing workflow '" + selected.name() + "'...\n");
        JarvisAsync.run(
                () -> core.automation().runWorkflow(selected, "AUTOMATION_CENTER"),
                exec -> {
                    activeExecutionId = null;
                    executionLogView.setText(exec.executionLog());
                    refreshLibraryAndHistory();
                },
                err -> executionLogView.appendText("\n[EXECUTION ERROR] " + err.getMessage())
        );
    }

    private record Bundle(List<Workflow> workflows, List<WorkflowExecution> executions) {
    }
}
