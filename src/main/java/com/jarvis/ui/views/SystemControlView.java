package com.jarvis.ui.views;

import com.jarvis.computer.ProcessManager.ProcessSnapshot;
import com.jarvis.computer.SystemInformationService.StorageVolume;
import com.jarvis.computer.SystemInformationService.SystemTelemetry;
import com.jarvis.core.JarvisCore;
import com.jarvis.model.ConfigModels.RegisteredApp;
import com.jarvis.ui.JarvisAsync;
import com.jarvis.util.OSDetector;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Slider;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.sql.SQLException;
import java.util.List;

/**
 * SCREEN 4 — SYSTEM CONTROL
 * Real OSHI CPU, RAM, Storage, and OS metrics, live Process Manager, Application Registry & Launcher,
 * Volume Controller, and Desktop System Actions.
 */
public class SystemControlView extends BorderPane {

    private final JarvisCore core;
    private final Label osHeaderLabel;
    private final ProgressBar cpuBar;
    private final Label cpuLabel;
    private final ProgressBar ramBar;
    private final Label ramLabel;
    private final ListView<String> storageList;
    private final TableView<ProcessSnapshot> processTable;
    private final ListView<String> registeredAppList;
    private final Label actionStatusLabel;

    public SystemControlView(JarvisCore core) {
        this.core = core;
        setPadding(new Insets(18));

        Label title = new Label("DESKTOP SYSTEM CONTROL");
        title.getStyleClass().add("screen-title");
        this.osHeaderLabel = new Label("Initializing live OSHI hardware telemetry...");
        osHeaderLabel.getStyleClass().add("screen-subtitle");

        Button btnRefresh = new Button("Refresh Telemetry & Processes");
        btnRefresh.setId("btnRefreshTelemetry");
        btnRefresh.getStyleClass().add("primary-button");
        btnRefresh.setOnAction(e -> refreshAll());

        HBox topRow = new HBox(16, new VBox(2, title, osHeaderLabel), btnRefresh);
        topRow.setAlignment(Pos.CENTER_LEFT);
        BorderPane.setMargin(topRow, new Insets(0, 0, 12, 0));
        setTop(topRow);

        // Hardware Metrics Panel
        this.cpuBar = new ProgressBar(0);
        cpuBar.setMaxWidth(Double.MAX_VALUE);
        this.cpuLabel = new Label("CPU: --%");

        this.ramBar = new ProgressBar(0);
        ramBar.setMaxWidth(Double.MAX_VALUE);
        this.ramLabel = new Label("RAM: -- / -- GB");

        this.storageList = new ListView<>();
        storageList.setPrefHeight(95);

        // Running Processes Table
        this.processTable = new TableView<>();
        TableColumn<ProcessSnapshot, Number> colPid = new TableColumn<>("PID");
        colPid.setCellValueFactory(c -> new SimpleIntegerProperty(c.getValue().pid()));
        colPid.setPrefWidth(75);

        TableColumn<ProcessSnapshot, String> colName = new TableColumn<>("Process");
        colName.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().name()));
        colName.setPrefWidth(190);

        TableColumn<ProcessSnapshot, String> colUser = new TableColumn<>("User");
        colUser.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().user()));
        colUser.setPrefWidth(110);

        TableColumn<ProcessSnapshot, String> colMem = new TableColumn<>("RAM (MB)");
        colMem.setCellValueFactory(c -> new SimpleStringProperty(String.format("%.1f", c.getValue().memoryMb())));
        colMem.setPrefWidth(95);

        processTable.getColumns().addAll(List.of(colPid, colName, colUser, colMem));
        VBox.setVgrow(processTable, Priority.ALWAYS);

        Button btnTerminate = new Button("Terminate Selected Process");
        btnTerminate.getStyleClass().add("danger-button");
        btnTerminate.setOnAction(e -> terminateSelectedProcess());

        VBox telemetryAndProcs = new VBox(8,
                new Label("LIVE HARDWARE TELEMETRY"),
                cpuLabel, cpuBar,
                ramLabel, ramBar,
                new Label("MOUNTED STORAGE VOLUMES"),
                storageList,
                new Label("RUNNING OS PROCESSES"),
                processTable,
                btnTerminate
        );
        telemetryAndProcs.getStyleClass().add("surface-panel");
        setCenter(telemetryAndProcs);

        // Right Panel: Application Launcher, Registry & System Actions
        this.registeredAppList = new ListView<>();
        registeredAppList.setPrefHeight(160);

        TextField appNameField = new TextField();
        appNameField.setPromptText("App name (e.g., IntelliJ IDEA)");
        TextField appPathField = new TextField();
        appPathField.setPromptText("Executable path or command");

        Button btnRegisterApp = new Button("Register Favorite App");
        btnRegisterApp.setOnAction(e -> registerApp(appNameField.getText(), appPathField.getText()));

        Button btnLaunchSelected = new Button("Launch App");
        btnLaunchSelected.getStyleClass().add("primary-button");
        btnLaunchSelected.setOnAction(e -> {
            String target = !appNameField.getText().isBlank() ? appNameField.getText() : extractSelectedAppName();
            if (target != null && !target.isBlank()) {
                runSystemAction(() -> core.systemControl().launcher().launchApplication(core.activeUserId(), target, "UI_OPERATOR").summary());
            }
        });

        Slider volSlider = new Slider(0, 100, 50);
        Button btnSetVol = new Button("Apply Volume");
        btnSetVol.setOnAction(e -> runSystemAction(() ->
                core.systemControl().volume().setVolume((int) Math.round(volSlider.getValue()), "UI_OPERATOR").summary()));

        Button btnDownloads = new Button("Open Downloads");
        btnDownloads.setOnAction(e -> runSystemAction(() ->
                core.systemControl().launcher().openStandardFolder("downloads", "UI_OPERATOR").summary()));

        Button btnLock = new Button("Lock Workstation");
        btnLock.getStyleClass().add("danger-button");
        btnLock.setOnAction(e -> runSystemAction(() ->
                core.systemControl().windows().lockWorkstation("UI_OPERATOR").summary()));

        this.actionStatusLabel = new Label("Ready");
        actionStatusLabel.setWrapText(true);
        actionStatusLabel.getStyleClass().add("muted-label");

        VBox rightBox = new VBox(9,
                new Label("FAVORITE & REGISTERED APPS"),
                registeredAppList,
                appNameField,
                appPathField,
                new HBox(8, btnRegisterApp, btnLaunchSelected),
                new Label("SYSTEM AUDIO & DESKTOP ACTIONS"),
                new HBox(8, volSlider, btnSetVol),
                new HBox(8, btnDownloads, btnLock),
                actionStatusLabel
        );
        rightBox.getStyleClass().add("surface-panel");
        rightBox.setPrefWidth(345);
        BorderPane.setMargin(rightBox, new Insets(0, 0, 0, 14));
        setRight(rightBox);

        refreshAll();
    }

    public final void refreshAll() {
        JarvisAsync.run(
                () -> {
                    SystemTelemetry tel = core.systemControl().systemInfo().captureTelemetry();
                    List<ProcessSnapshot> procs = core.systemControl().processes().listTopProcesses(35);
                    List<RegisteredApp> apps = loadRegisteredApps();
                    return new RefreshBundle(tel, procs, apps);
                },
                bundle -> {
                    SystemTelemetry t = bundle.telemetry();
                    osHeaderLabel.setText(t.osDescription() + " • " + t.processorName() + " (" + t.logicalCores() + " logical cores)");
                    cpuBar.setProgress(Math.min(1.0, t.cpuUsagePercent() / 100.0));
                    cpuLabel.setText(String.format("CPU Load: %.1f%%", t.cpuUsagePercent()));
                    ramBar.setProgress(Math.min(1.0, t.memoryUsagePercent() / 100.0));
                    ramLabel.setText(String.format("Memory: %.2f GB / %.2f GB (%.1f%%)",
                            t.memoryUsedGb(), t.memoryTotalGb(), t.memoryUsagePercent()));

                    List<String> vols = t.volumes().stream()
                            .map(v -> String.format("%s (%s) — %.1f / %.1f GB (%.0f%%)",
                                    v.mount(), v.name(), v.usedGb(), v.totalGb(), v.usagePercent()))
                            .toList();
                    storageList.setItems(FXCollections.observableArrayList(vols));
                    processTable.setItems(FXCollections.observableArrayList(bundle.processes()));

                    List<String> appLabels = bundle.apps().stream()
                            .map(a -> a.appName() + " -> " + a.executablePath() + " [" + a.osPlatform() + "]")
                            .toList();
                    registeredAppList.setItems(FXCollections.observableArrayList(appLabels));
                },
                err -> actionStatusLabel.setText("Telemetry refresh failed: " + err.getMessage())
        );
    }

    private void registerApp(String name, String execPath) {
        if (name == null || name.isBlank() || execPath == null || execPath.isBlank()) {
            actionStatusLabel.setText("Provide both App Name and Executable Path.");
            return;
        }
        JarvisAsync.run(
                () -> core.settingsDao().upsertApplication(
                        core.activeUserId(), name.trim(), name.toLowerCase(), execPath.trim(), "", OSDetector.current().name(), true
                ),
                saved -> {
                    actionStatusLabel.setText("Registered application '" + saved.appName() + "'.");
                    refreshAll();
                },
                err -> actionStatusLabel.setText("Failed registering app: " + err.getMessage())
        );
    }

    private void terminateSelectedProcess() {
        ProcessSnapshot sel = processTable.getSelectionModel().getSelectedItem();
        if (sel == null) {
            return;
        }
        runSystemAction(() -> core.systemControl().processes().terminateProcess(sel.pid(), "UI_OPERATOR").summary());
    }

    private void runSystemAction(java.util.concurrent.Callable<String> call) {
        JarvisAsync.run(call, msg -> {
            actionStatusLabel.setText(msg);
            refreshAll();
        }, err -> actionStatusLabel.setText("Action error: " + err.getMessage()));
    }

    private String extractSelectedAppName() {
        String sel = registeredAppList.getSelectionModel().getSelectedItem();
        if (sel == null || !sel.contains(" -> ")) {
            return sel;
        }
        return sel.substring(0, sel.indexOf(" -> ")).trim();
    }

    private List<RegisteredApp> loadRegisteredApps() {
        try {
            return core.settingsDao().listApplications(core.activeUserId());
        } catch (SQLException e) {
            return List.of();
        }
    }

    private record RefreshBundle(SystemTelemetry telemetry, List<ProcessSnapshot> processes, List<RegisteredApp> apps) {
    }
}
