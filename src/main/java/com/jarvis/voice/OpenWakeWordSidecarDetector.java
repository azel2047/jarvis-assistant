package com.jarvis.voice;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.Map;
import java.util.function.DoubleConsumer;

public class OpenWakeWordSidecarDetector implements WakeWordDetector {

    private final VoiceSidecarClient sidecarClient;
    private volatile String wakePhrase = "Hey JARVIS";
    private volatile double sensitivity = 0.65;
    private volatile boolean active = false;
    private volatile String lastStatusDetail = "Idle (local wake-word standby)";

    public OpenWakeWordSidecarDetector(VoiceSidecarClient sidecarClient) {
        this.sidecarClient = sidecarClient;
    }

    @Override
    public boolean startListening(String deviceName, double sensitivity, DoubleConsumer onWakeDetected) {
        this.sensitivity = Math.max(0.1, Math.min(0.99, sensitivity));
        sidecarClient.setWakeWordEventCallback(onWakeDetected);
        try {
            JsonNode resp = sidecarClient.sendRequest("start_wakeword_stream", Map.of(
                    "threshold", this.sensitivity,
                    "device", deviceName == null ? "DEFAULT" : deviceName
            ), 8);
            if (resp.path("ok").asBoolean(false)) {
                this.active = true;
                this.lastStatusDetail = "openWakeWord active locally ('" + wakePhrase + "', threshold=" + this.sensitivity + ")";
                return true;
            }
            this.active = false;
            this.lastStatusDetail = "openWakeWord unavailable: " + resp.path("error").asText("Install voice-engine requirements");
            return false;
        } catch (IOException e) {
            this.active = false;
            this.lastStatusDetail = "openWakeWord sidecar offline: " + e.getMessage();
            return false;
        }
    }

    @Override
    public void stopListening() {
        if (!active) {
            return;
        }
        active = false;
        try {
            sidecarClient.sendRequest("stop_wakeword_stream", Map.of(), 3);
        } catch (IOException ignored) {
        }
        lastStatusDetail = "Stopped";
    }

    @Override
    public WakeWordStatus status() {
        boolean ready = false;
        try {
            JsonNode health = sidecarClient.sendRequest("health", Map.of(), 3);
            ready = health.path("openWakeWord").asBoolean(false);
            if (!active) {
                lastStatusDetail = health.path("message").asText(lastStatusDetail);
            }
        } catch (IOException e) {
            lastStatusDetail = "Sidecar unreachable: " + e.getMessage();
        }
        return new WakeWordStatus(ready, active, wakePhrase, sensitivity, lastStatusDetail);
    }

    @Override
    public void setWakePhrase(String phrase) {
        if (phrase != null && !phrase.isBlank()) {
            this.wakePhrase = phrase.trim();
        }
    }

    @Override
    public void setSensitivity(double sensitivity) {
        this.sensitivity = Math.max(0.1, Math.min(0.99, sensitivity));
    }
}
