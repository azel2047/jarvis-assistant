package com.jarvis.ui;

import javafx.application.Platform;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.GraphicsEnvironment;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.image.BufferedImage;

/**
 * Integrates J.A.R.V.I.S with the OS System Tray where supported so the assistant can persist in the background.
 */
public class SystemTrayManager implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(SystemTrayManager.class);
    private TrayIcon trayIcon;

    public boolean installIfSupported(Stage primaryStage, Runnable onQuickCommand, Runnable onFullShutdown) {
        if (GraphicsEnvironment.isHeadless() || !SystemTray.isSupported()) {
            return false;
        }
        try {
            BufferedImage iconImg = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
            var g = iconImg.createGraphics();
            g.setColor(new java.awt.Color(13, 20, 32));
            g.fillOval(0, 0, 15, 15);
            g.setColor(new java.awt.Color(105, 217, 255));
            g.drawOval(1, 1, 13, 13);
            g.fillOval(5, 5, 5, 5);
            g.dispose();

            PopupMenu menu = new PopupMenu();
            MenuItem openItem = new MenuItem("Show J.A.R.V.I.S");
            openItem.addActionListener(e -> Platform.runLater(() -> {
                primaryStage.show();
                primaryStage.toFront();
            }));

            MenuItem quickItem = new MenuItem("Quick Command");
            quickItem.addActionListener(e -> Platform.runLater(onQuickCommand));

            MenuItem quitItem = new MenuItem("Exit J.A.R.V.I.S");
            quitItem.addActionListener(e -> Platform.runLater(onFullShutdown));

            menu.add(openItem);
            menu.add(quickItem);
            menu.addSeparator();
            menu.add(quitItem);

            this.trayIcon = new TrayIcon(iconImg, "J.A.R.V.I.S Assistant", menu);
            this.trayIcon.setImageAutoSize(true);
            this.trayIcon.addActionListener(e -> Platform.runLater(() -> {
                primaryStage.show();
                primaryStage.toFront();
            }));
            SystemTray.getSystemTray().add(this.trayIcon);
            return true;
        } catch (Exception e) {
            log.debug("System tray not installed: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public void close() {
        if (trayIcon != null && !GraphicsEnvironment.isHeadless() && SystemTray.isSupported()) {
            SystemTray.getSystemTray().remove(trayIcon);
        }
    }
}
