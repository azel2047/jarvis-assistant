package com.jarvis.model;

public enum AssistantState {
    IDLE("Idle"),
    LISTENING("Listening"),
    PROCESSING("Processing"),
    SPEAKING("Speaking"),
    EXECUTING("Executing"),
    ERROR("Error"),
    OFFLINE("Offline");

    private final String label;

    AssistantState(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
