package com.jarvis.model;

public enum MemoryCategory {
    USER_PREFERENCE("User Preferences"),
    PERSONAL_PROFILE("Personal Profile"),
    PROJECT("Projects"),
    IMPORTANT_FACT("Important Facts"),
    CONVERSATION_SUMMARY("Conversation Summaries"),
    USER_NOTE("User Notes"),
    FREQUENT_COMMAND("Frequent Commands"),
    TASK_HISTORY("Task History");

    private final String displayName;

    MemoryCategory(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
