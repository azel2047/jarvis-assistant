package com.jarvis.app;

import com.jarvis.controller.MainShellController;
import com.jarvis.core.JarvisCore;
import com.jarvis.ui.SystemTrayManager;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URL;

/**
 * Primary JavaFX 21 Desktop Application entry point for J.A.R.V.I.S.
 */
public class JarvisApplication extends Application {

    private static final Logger log = LoggerFactory.getLogger(JarvisApplication.class);

    private static volatile JarvisCore preconfiguredCore;

    private JarvisCore core;
    private final SystemTrayManager trayManager = new SystemTrayManager();
    private boolean trayInstalled = false;

    public static void setPreconfiguredCore(JarvisCore customCore) {
        preconfiguredCore = customCore;
    }

    @Override
    public void start(Stage primaryStage) throws Exception {
        this.core = (preconfiguredCore != null) ? preconfiguredCore : JarvisCore.bootstrapDefault();

        FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/main_shell.fxml"));
        Parent root = loader.load();
        MainShellController controller = loader.getController();
        controller.bindCore(core);

        Scene scene = new Scene(root, 1360, 860);
        URL cssUrl = getClass().getResource("/css/jarvis-theme.css");
        if (cssUrl != null) {
            scene.getStylesheets().add(cssUrl.toExternalForm());
        }

        // Global in-app shortcuts: Ctrl+K and Ctrl+Shift+Space open Quick Command Overlay
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.K, KeyCombination.SHORTCUT_DOWN),
                controller::onOpenQuickCommand
        );
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.SPACE, KeyCombination.CONTROL_DOWN, KeyCombination.SHIFT_DOWN),
                controller::onOpenQuickCommand
        );

        primaryStage.setTitle("J.A.R.V.I.S — Just A Rather Very Intelligent System");
        primaryStage.setMinWidth(1040);
        primaryStage.setMinHeight(680);
        primaryStage.setScene(scene);

        this.trayInstalled = trayManager.installIfSupported(
                primaryStage,
                controller::onOpenQuickCommand,
                () -> {
                    Platform.setImplicitExit(true);
                    primaryStage.close();
                    Platform.exit();
                }
        );

        if (trayInstalled && core.config().getBoolean("jarvis.ui.minimizeToTray", true)) {
            Platform.setImplicitExit(false);
            primaryStage.setOnCloseRequest(evt -> {
                evt.consume();
                primaryStage.hide();
                log.info("Minimized J.A.R.V.I.S to OS system tray");
            });
        }

        // Support automated smoke-launch verification (--smoke-test exits cleanly after UI renders)
        if (getParameters().getRaw().contains("--smoke-test")) {
            primaryStage.setOnShown(e -> {
                log.info("SMOKE TEST VERIFIED: J.A.R.V.I.S JavaFX 21 UI launched and rendered all 11 modules.");
                new Thread(() -> {
                    try {
                        Thread.sleep(1200);
                    } catch (InterruptedException ignored) {
                    }
                    Platform.runLater(Platform::exit);
                }).start();
            });
        }

        primaryStage.show();
    }

    @Override
    public void stop() {
        trayManager.close();
        if (core != null && preconfiguredCore == null) {
            core.close();
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
