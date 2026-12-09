package com.jarvis.voice;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.Map;
import java.util.function.DoubleConsumer;

/**
 * Local Wake-Word Detection interface and openWakeWord sidecar implementation ("Hey JARVIS").
 */
public interface WakeWordDetector {

    record WakeWordStatus(boolean available, boolean active, String wakePhrase, double sensitivity, String statusDetail) {
    }

    boolean startListening(String deviceName, double sensitivity, DoubleConsumer onWakeDetected);

    void stopListening();

    WakeWordStatus status();

    void setWakePhrase(String phrase);

    void setSensitivity(double sensitivity);
}
