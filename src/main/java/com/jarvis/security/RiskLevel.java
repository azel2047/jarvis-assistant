package com.jarvis.security;

public enum RiskLevel {
    LOW(1),
    MEDIUM(2),
    HIGH(3);

    private final int severity;

    RiskLevel(int severity) {
        this.severity = severity;
    }

    public int severity() {
        return severity;
    }

    public boolean requiresMandatoryConfirmation() {
        return this == HIGH;
    }
}
