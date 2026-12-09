package com.jarvis.model;

public enum VoicePipelineState {
    IDLE,
    WAKE_WORD_DETECTED,
    LISTENING,
    SPEECH_RECOGNITION,
    INTENT_PROCESSING,
    AI_REASONING,
    TOOL_EXECUTION,
    RESPONSE_GENERATION,
    TEXT_TO_SPEECH
}
