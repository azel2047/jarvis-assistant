package com.jarvis.voice;

import java.util.List;

public interface TextToSpeechEngine {

    String engineId();

    String displayName();

    boolean isAvailable();

    List<String> listVoices();

    boolean speakChunk(String text, String voice, double speed, double volume);

    void stopSpeaking();

    boolean isSpeaking();
}
