package com.jarvis.computer;

import com.jarvis.computer.OSAdapter.CommandOutcome;
import com.jarvis.security.PermissionManager;

public class WindowManager {

    private final OSAdapterRegistry adapterRegistry;
    private final PermissionManager permissionManager;

    public WindowManager(OSAdapterRegistry adapterRegistry, PermissionManager permissionManager) {
        this.adapterRegistry = adapterRegistry;
        this.permissionManager = permissionManager;
    }

    public String activeWindowTitle() {
        return adapterRegistry.current().getActiveWindowTitle();
    }

    public CommandOutcome closeActiveApplication(String actor) {
        String title = activeWindowTitle();
        var decision = permissionManager.authorize(
                "close_application",
                "Close active window: " + title,
                "{\"window\":\"" + title + "\"}",
                actor
        );
        if (!decision.permitted()) {
            return new CommandOutcome(false, 1, "", decision.reason());
        }
        return adapterRegistry.current().closeActiveWindow();
    }

    public CommandOutcome lockWorkstation(String actor) {
        var decision = permissionManager.authorize(
                "lock_workstation",
                "Lock computer session",
                "{}",
                actor
        );
        if (!decision.permitted()) {
            return new CommandOutcome(false, 1, "", decision.reason());
        }
        return adapterRegistry.current().lockWorkstation();
    }
}
