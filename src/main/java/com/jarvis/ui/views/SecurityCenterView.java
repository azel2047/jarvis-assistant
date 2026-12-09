package com.jarvis.ui.views;

import com.jarvis.core.JarvisCore;
import com.jarvis.model.SecurityModels.ActionApproval;
import com.jarvis.model.SecurityModels.ActivityLog;
import com.jarvis.model.SecurityModels.ToolPermission;
import com.jarvis.security.RiskLevel;
import com.jarvis.ui.JarvisAsync;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.List;

/**
 * SCREEN 10 — SECURITY CENTER
 * Tool Permission Registry (LOW / MEDIUM / HIGH risk), Pending Action Approvals queue,
 * Redacted System Activity Audit Logs, and Privacy Controls.
 */
public class SecurityCenterView extends BorderPane {

    private final JarvisCore core;
    private final TableView<ToolPermission> permissionTable;
    private final TableView<ActionApproval> pendingApprovalsTable;
    private final TableView<ActivityLog> auditLogsTable;
    private final Label statusLabel;

    public SecurityCenterView(JarvisCore core) {
        this.core = core;
        setPadding(new Insets(18));

        Label header = new Label("SECURITY & PERMISSION GOVERNANCE CENTER");
        header.getStyleClass().add("screen-title");
        Label sub = new Label("Mandatory HIGH-risk confirmation enforcement, tool access registry, approval queue, and redacted audit trail");
        sub.getStyleClass().add("screen-subtitle");

        Button btnRefresh = new Button("Refresh Security State");
        btnRefresh.setId("btnRefreshSecurity");
        btnRefresh.getStyleClass().add("primary-button");
        btnRefresh.setOnAction(e -> refreshAll());

        this.statusLabel = new Label("All tool executions pass through PermissionManager.");
        statusLabel.getStyleClass().add("muted-label");

        VBox topBox = new VBox(4, header, sub, new HBox(12, btnRefresh, statusLabel));
        BorderPane.setMargin(topBox, new Insets(0, 0, 12, 0));
        setTop(topBox);

        // 1. Permission Registry Table
        this.permissionTable = new TableView<>();
        permissionTable.setId("permissionTable");
        TableColumn<ToolPermission, String> colTool = new TableColumn<>("Tool");
        colTool.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().toolName()));
        colTool.setPrefWidth(150);

        TableColumn<ToolPermission, String> colRisk = new TableColumn<>("Risk");
        colRisk.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().riskLevel().name()));
        colRisk.setPrefWidth(75);

        TableColumn<ToolPermission, String> colEnabled = new TableColumn<>("Enabled");
        colEnabled.setCellValueFactory(c -> new SimpleStringProperty(String.valueOf(c.getValue().enabled())));
        colEnabled.setPrefWidth(70);

        TableColumn<ToolPermission, String> colConfirm = new TableColumn<>("Confirm");
        colConfirm.setCellValueFactory(c -> new SimpleStringProperty(String.valueOf(c.getValue().requireConfirmation())));
        colConfirm.setPrefWidth(70);

        permissionTable.getColumns().addAll(List.of(colTool, colRisk, colEnabled, colConfirm));
        VBox.setVgrow(permissionTable, Priority.ALWAYS);

        ComboBox<RiskLevel> riskSelector = new ComboBox<>(FXCollections.observableArrayList(RiskLevel.values()));
        riskSelector.setValue(RiskLevel.MEDIUM);
        CheckBox enabledCheck = new CheckBox("Tool Enabled");
        enabledCheck.setSelected(true);
        CheckBox confirmCheck = new CheckBox("Require Confirmation");

        permissionTable.getSelectionModel().selectedItemProperty().addListener((obs, oldP, newP) -> {
            if (newP != null) {
                riskSelector.setValue(newP.riskLevel());
                enabledCheck.setSelected(newP.enabled());
                confirmCheck.setSelected(newP.requireConfirmation());
            }
        });

        Button btnUpdatePerm = new Button("Update Selected Tool Policy");
        btnUpdatePerm.setOnAction(e -> {
            ToolPermission sel = permissionTable.getSelectionModel().getSelectedItem();
            if (sel != null) {
                core.permissionManager().registry().updatePermission(
                        sel.toolName(), riskSelector.getValue(), enabledCheck.isSelected(), confirmCheck.isSelected()
                );
                statusLabel.setText("Updated policy for " + sel.toolName() + " (HIGH-risk tools always enforce confirmation).");
                refreshAll();
            }
        });

        VBox leftPermissions = new VBox(8,
                new Label("TOOL PERMISSION REGISTRY"),
                permissionTable,
                new HBox(10, riskSelector, enabledCheck, confirmCheck),
                btnUpdatePerm
        );
        leftPermissions.getStyleClass().add("surface-panel");
        leftPermissions.setPrefWidth(430);
        setLeft(leftPermissions);

        // 2. Pending Approvals & Audit Trail
        this.pendingApprovalsTable = new TableView<>();
        pendingApprovalsTable.setId("pendingApprovalsTable");
        pendingApprovalsTable.setPrefHeight(170);

        TableColumn<ActionApproval, String> colApId = new TableColumn<>("#");
        colApId.setCellValueFactory(c -> new SimpleStringProperty(String.valueOf(c.getValue().id())));
        colApId.setPrefWidth(55);

        TableColumn<ActionApproval, String> colApTool = new TableColumn<>("Tool");
        colApTool.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().toolName()));
        colApTool.setPrefWidth(135);

        TableColumn<ActionApproval, String> colApRisk = new TableColumn<>("Risk");
        colApRisk.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().riskLevel().name()));
        colApRisk.setPrefWidth(70);

        TableColumn<ActionApproval, String> colApSummary = new TableColumn<>("Requested Action");
        colApSummary.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().actionSummary()));
        colApSummary.setPrefWidth(320);

        pendingApprovalsTable.getColumns().addAll(List.of(colApId, colApTool, colApRisk, colApSummary));

        Button btnApprove = new Button("Approve Selected");
        btnApprove.setId("btnApproveAction");
        btnApprove.getStyleClass().add("success-button");
        btnApprove.setOnAction(e -> decideSelectedApproval(true));

        Button btnReject = new Button("Reject Selected");
        btnReject.setId("btnRejectAction");
        btnReject.getStyleClass().add("danger-button");
        btnReject.setOnAction(e -> decideSelectedApproval(false));

        this.auditLogsTable = new TableView<>();
        auditLogsTable.setId("auditLogsTable");
        TableColumn<ActivityLog, String> colLogCat = new TableColumn<>("Category");
        colLogCat.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().eventCategory()));
        colLogCat.setPrefWidth(115);

        TableColumn<ActivityLog, String> colLogAct = new TableColumn<>("Action");
        colLogAct.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().eventAction()));
        colLogAct.setPrefWidth(145);

        TableColumn<ActivityLog, String> colLogOut = new TableColumn<>("Outcome");
        colLogOut.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().outcome()));
        colLogOut.setPrefWidth(85);

        TableColumn<ActivityLog, String> colLogDet = new TableColumn<>("Redacted Audit Details");
        colLogDet.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().detailsRedacted()));
        colLogDet.setPrefWidth(360);

        auditLogsTable.getColumns().addAll(List.of(colLogCat, colLogAct, colLogOut, colLogDet));
        VBox.setVgrow(auditLogsTable, Priority.ALWAYS);

        VBox rightAudit = new VBox(8,
                new Label("PENDING ACTION APPROVALS"),
                pendingApprovalsTable,
                new HBox(10, btnApprove, btnReject),
                new Label("COMPLETE SYSTEM AUDIT LOG (SECRETS AUTOMATICALLY REDACTED)"),
                auditLogsTable
        );
        rightAudit.getStyleClass().add("surface-panel");
        BorderPane.setMargin(rightAudit, new Insets(0, 0, 0, 14));
        setCenter(rightAudit);

        refreshAll();
    }

    public final void refreshAll() {
        JarvisAsync.run(
                () -> new SecurityBundle(
                        core.permissionManager().registry().listAll(),
                        core.permissionManager().approvalService().listPendingApprovals(),
                        core.auditLogs().recentLogs(120)
                ),
                b -> {
                    permissionTable.setItems(FXCollections.observableArrayList(b.permissions()));
                    pendingApprovalsTable.setItems(FXCollections.observableArrayList(b.pendingApprovals()));
                    auditLogsTable.setItems(FXCollections.observableArrayList(b.auditLogs()));
                },
                null
        );
    }

    private void decideSelectedApproval(boolean approve) {
        ActionApproval sel = pendingApprovalsTable.getSelectionModel().getSelectedItem();
        if (sel == null) {
            return;
        }
        core.permissionManager().approvalService().resolveApproval(sel.id(), approve, "SECURITY_CENTER_UI");
        statusLabel.setText((approve ? "Approved" : "Rejected") + " request #" + sel.id());
        refreshAll();
    }

    private record SecurityBundle(List<ToolPermission> permissions,
                                  List<ActionApproval> pendingApprovals,
                                  List<ActivityLog> auditLogs) {
    }
}
