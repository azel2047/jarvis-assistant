package com.jarvis.app;

/**
 * Non-Application main class entry point enabling fat-JAR and jpackage native bundle launches on Java 21.
 */
public final class JarvisLauncher {

    private JarvisLauncher() {
    }

    public static void main(String[] args) {
        JarvisApplication.main(args);
    }
}
