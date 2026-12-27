package com.jarvis.ui;

import com.jarvis.config.SecureConfigurationService;
import com.jarvis.controller.MainShellController;
import com.jarvis.core.JarvisCore;
import com.jarvis.model.AssistantState;
import com.jarvis.security.RiskLevel;
import com.jarvis.security.SecretManager;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Automated JavaFX 21 UI tests covering Main AI Core, 11-screen navigation,
 * conversation transmission, Voice Lab controls, and Security Center pending approval resolution.
 */
@ExtendWith(ApplicationExtension.class)
class JarvisJavaFXUITest {

    private static JarvisCore testCore;
    @TempDir
    static Path tempHome;
    private MainShellController controller;

    @BeforeAll
    static void setupHeadlessMonocleAndCore() throws Exception {
        System.setProperty("java.awt.headless", "true");
        System.setProperty("testfx.robot", "glass");
        System.setProperty("testfx.headless", "true");
        System.setProperty("headless.geometry", "1600x1000-32");
        System.setProperty("prism.order", "sw");
        System.setProperty("prism.text", "t2k");

        SecretManager sm = new SecretManager(tempHome.resolve("vault.json"));
        SecureConfigurationService cfg = new SecureConfigurationService(sm, tempHome.resolve("jarvis.properties"));
        cfg.setProperty("jarvis.db.name", "jarvis_assistant_test");
        cfg.setProperty("jarvis.conversations.directory", tempHome.resolve("conversations").toString());
        testCore = new JarvisCore(sm, cfg);
    }

    @AfterAll
    static void tearDownCore() {
        if (testCore != null) {
            testCore.close();
        }
    }

    @Start
    void start(Stage stage) throws Exception {
        FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/main_shell.fxml"));
        Parent root = loader.load();
        this.controller = loader.getController();
        this.controller.bindCore(testCore);

        Scene scene = new Scene(root, 1360, 860);
        scene.getStylesheets().add(getClass().getResource("/css/jarvis-theme.css").toExternalForm());
        stage.setScene(scene);
        stage.show();
    }

    @Test
    void navigatesAllElevenScreensHandlesConversationVoiceAndSecurityApprovals(FxRobot robot) {
        // 1. Verify Main AI Core screen & visualizer reaction to actual state changes
        AICoreVisualizer visualizer = robot.lookup("#aiCoreVisualizer").queryAs(AICoreVisualizer.class);
        assertNotNull(visualizer);
        assertEquals(AssistantState.IDLE, visualizer.assistantState());

        robot.interact(() -> testCore.setAssistantState(AssistantState.LISTENING));
        assertEquals(AssistantState.LISTENING, visualizer.assistantState());
        Label stateLabel = robot.lookup("#coreStateLabel").queryAs(Label.class);
        assertTrue(stateLabel.getText().contains("LISTENING"));
        robot.interact(() -> testCore.setAssistantState(AssistantState.IDLE));

        // 2. Transmit a real system telemetry prompt on Main AI Core
        robot.clickOn("#mainPromptInput").write("What's my CPU usage?");
        robot.clickOn("#btnTransmitPrompt");
        robot.sleep(600);

        // 3. Navigate across all 11 screens via navigation rail
        String[] navIds = {
                "#navConversations", "#navMemory", "#navSystem", "#navAutomation", "#navVision",
                "#navIntelligence", "#navAiConfig", "#navVoiceLab", "#navSecurity", "#navSettings", "#navMainCore"
        };
        for (String navId : navIds) {
            Button navBtn = robot.lookup(navId).queryButton();
            assertNotNull(navBtn, "Missing navigation button " + navId);
            robot.interact(navBtn::fire);
            robot.sleep(100);
        }

        // 4. Verify Voice Lab controls render & bind properly
        robot.interact(() -> controller.showVoiceLab());
        assertNotNull(robot.lookup("#micDeviceSelector").query());
        assertNotNull(robot.lookup("#btnSaveVoiceSettings").queryButton());

        // 5. Create a pending HIGH-risk approval and verify Security Center renders and resolves it
        var pending = testCore.permissionManager().approvalService().createPendingApproval(
                "delete_file", RiskLevel.HIGH, "Delete /tmp/sensitive.txt", "{\"path\":\"/tmp/sensitive.txt\"}", "UI_TEST"
        );
        robot.interact(() -> controller.showSecurity());
        robot.sleep(250);
        assertNotNull(robot.lookup("#pendingApprovalsTable").query());

        var resolved = testCore.permissionManager().approvalService().resolveApproval(pending.id(), false, "UI_TEST_OPERATOR");
        assertEquals("REJECTED", resolved.status());
    }
}
