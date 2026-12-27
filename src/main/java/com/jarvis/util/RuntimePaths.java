package com.jarvis.util;

import java.nio.file.Files;
import java.nio.file.Path;

public final class RuntimePaths {
    private RuntimePaths() { }

    public static Path resource(Path path) {
        if (path.isAbsolute()) return path.normalize();
        String home = System.getProperty("jarvis.home", System.getenv("JARVIS_HOME"));
        if (home != null && !home.isBlank()) return Path.of(home).toAbsolutePath().resolve(path).normalize();
        try {
            Path location = Path.of(RuntimePaths.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path base = Files.isDirectory(location) ? location : location.getParent();
            // jpackage keeps resources beside the JAR; Maven uses target/classes under the source checkout.
            for (int depth = 0; base != null && depth < 3; depth++, base = base.getParent()) {
                Path candidate = base.resolve(path).normalize();
                if (Files.isRegularFile(candidate)) return candidate;
            }
            return (Files.isDirectory(location) ? location : location.getParent()).resolve(path).normalize();
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot locate application resources; set JARVIS_HOME", exception);
        }
    }
}
