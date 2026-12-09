package com.jarvis.computer;

import com.jarvis.computer.OSAdapter.CommandOutcome;

public class MediaController {

    private final OSAdapterRegistry adapterRegistry;

    public MediaController(OSAdapterRegistry adapterRegistry) {
        this.adapterRegistry = adapterRegistry;
    }

    public CommandOutcome playPause() {
        return adapterRegistry.current().mediaControl("PLAY_PAUSE");
    }

    public CommandOutcome nextTrack() {
        return adapterRegistry.current().mediaControl("NEXT");
    }

    public CommandOutcome previousTrack() {
        return adapterRegistry.current().mediaControl("PREVIOUS");
    }
}
