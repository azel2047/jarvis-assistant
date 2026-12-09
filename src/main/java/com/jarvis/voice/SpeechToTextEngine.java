package com.jarvis.voice;

import java.nio.file.Path;

public interface SpeechToTextEngine {

    record TranscriptionResult(boolean success, String text, String language, String diagnosticMessage) {
    }

    String engineName();

    boolean isReady();

    String statusSummary();

    TranscriptionResult transcribe(Path wavFile, String languageCode);
}
