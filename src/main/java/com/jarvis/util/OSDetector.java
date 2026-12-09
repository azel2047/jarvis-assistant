package com.jarvis.util;

import java.util.Locale;

public final class OSDetector {

    private static final OSPlatform CURRENT_OS = detectOs();
    private static final String CURRENT_ARCH = detectArch();

    private OSDetector() {
    }

    private static OSPlatform detectOs() {
        String osName = System.getProperty("os.name", "linux").toLowerCase(Locale.ROOT);
        if (osName.contains("mac") || osName.contains("darwin")) {
            return OSPlatform.MACOS;
        }
        if (osName.contains("win")) {
            return OSPlatform.WINDOWS;
        }
        return OSPlatform.LINUX;
    }

    private static String detectArch() {
        String arch = System.getProperty("os.arch", "unknown").toLowerCase(Locale.ROOT);
        if (arch.contains("aarch64") || arch.contains("arm64")) {
            return "arm64";
        }
        if (arch.contains("amd64") || arch.contains("x86_64")) {
            return "x64";
        }
        return arch;
    }

    public static OSPlatform current() {
        return CURRENT_OS;
    }

    public static String architecture() {
        return CURRENT_ARCH;
    }

    public static boolean isAppleSilicon() {
        return CURRENT_OS == OSPlatform.MACOS && "arm64".equals(CURRENT_ARCH);
    }

    public static boolean isMacIntel() {
        return CURRENT_OS == OSPlatform.MACOS && "x64".equals(CURRENT_ARCH);
    }

    public static String platformProfile() {
        return switch (CURRENT_OS) {
            case MACOS -> "arm64".equals(CURRENT_ARCH) ? "macOS Apple Silicon (arm64)" : "macOS Intel (" + CURRENT_ARCH + ")";
            case WINDOWS -> "Windows (" + CURRENT_ARCH + ")";
            case LINUX -> "Linux (" + CURRENT_ARCH + ")";
        };
    }

    public static boolean isMac() {
        return CURRENT_OS == OSPlatform.MACOS;
    }

    public static boolean isWindows() {
        return CURRENT_OS == OSPlatform.WINDOWS;
    }

    public static boolean isLinux() {
        return CURRENT_OS == OSPlatform.LINUX;
    }

    public static String expandUserPath(String rawPath) {
        if (rawPath == null) {
            return "";
        }
        String home = System.getProperty("user.home", ".");
        return rawPath
                .replace("${user.home}", home)
                .replaceFirst("^~(?=/|\\\\|$)", home);
    }
}
