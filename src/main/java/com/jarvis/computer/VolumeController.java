package com.jarvis.computer;

import com.jarvis.computer.OSAdapter.CommandOutcome;
import com.jarvis.security.PermissionManager;

public class VolumeController {

    private final OSAdapterRegistry adapterRegistry;
    private final PermissionManager permissionManager;

    public VolumeController(OSAdapterRegistry adapterRegistry, PermissionManager permissionManager) {
        this.adapterRegistry = adapterRegistry;
        this.permissionManager = permissionManager;
    }

    public CommandOutcome setVolume(int percent, String actor) {
        int clamped = Math.max(0, Math.min(100, percent));
        var decision = permissionManager.authorize(
                "set_volume",
                "Set system speaker volume to " + clamped + "%",
                "{\"percent\":" + clamped + "}",
                actor
        );
        if (!decision.permitted()) {
            return new CommandOutcome(false, 1, "", decision.reason());
        }
        CommandOutcome outcome = adapterRegistry.current().setVolumePercent(clamped);
        if (outcome.success()) {
            int readback = adapterRegistry.current().getVolumePercent();
            String msg = readback >= 0
                    ? "System volume set and verified at " + readback + "%"
                    : "System volume command succeeded (" + clamped + "%)";
            return new CommandOutcome(true, 0, msg, "");
        }
        return new CommandOutcome(false, outcome.exitCode(), "", "Unable to adjust audio mixer volume on this host: " + outcome.stderr());
    }

    public int getVolume() {
        return adapterRegistry.current().getVolumePercent();
    }

    public CommandOutcome setMuted(boolean muted, String actor) {
        var decision = permissionManager.authorize(
                "set_volume",
                (muted ? "Mute" : "Unmute") + " system speaker audio",
                "{\"muted\":" + muted + "}",
                actor
        );
        if (!decision.permitted()) {
            return new CommandOutcome(false, 1, "", decision.reason());
        }
        return adapterRegistry.current().setMuted(muted);
    }
}
