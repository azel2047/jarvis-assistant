package com.jarvis.security;

import com.jarvis.util.OSDetector;
import com.jarvis.util.OSPlatform;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Native OS keyring integration prioritizing:
 * - macOS Keychain (`/usr/bin/security -i` stdin mode so secrets never appear in `ps` arguments)
 * - Windows Credential Manager (`Windows.Security.Credentials.PasswordVault` reading secret via PowerShell stdin)
 * - Linux Secret Service (`secret-tool` / `org.freedesktop.secrets` reading secret via stdin)
 */
public interface NativeCredentialBackend {

    String SERVICE_NAME = "com.jarvis.assistant";

    String backendName();

    boolean isAvailable();

    boolean store(String keyRef, String secret);

    Optional<String> retrieve(String keyRef);

    boolean delete(String keyRef);

    static NativeCredentialBackend forCurrentOS() {
        return forPlatform(OSDetector.current());
    }

    static NativeCredentialBackend forPlatform(OSPlatform platform) {
        return switch (platform) {
            case MACOS -> new MacOSKeychainBackend();
            case WINDOWS -> new WindowsCredentialManagerBackend();
            case LINUX -> new LinuxSecretServiceBackend();
        };
    }

    final class MacOSKeychainBackend implements NativeCredentialBackend {
        @Override
        public String backendName() {
            return "macOS Keychain";
        }

        @Override
        public boolean isAvailable() {
            return OSDetector.isMac() && runCommand(List.of("/usr/bin/security", "help"), null, 3).exitCode == 0;
        }

        @Override
        public boolean store(String keyRef, String secret) {
            if (!OSDetector.isMac()) {
                return false;
            }
            String safeKey = sanitizeIdentifier(keyRef);
            String escapedSecret = secret.replace("\\", "\\\\").replace("\"", "\\\"");
            // Feed add-generic-password through `security -i` stdin so the secret is never exposed in process args
            String interactiveLine = "add-generic-password -U -a \"" + safeKey + "\" -s \"" + SERVICE_NAME + "\" -w \"" + escapedSecret + "\"\n";
            ExecResult res = runCommand(List.of("/usr/bin/security", "-i"), interactiveLine, 5);
            return res.exitCode == 0;
        }

        @Override
        public Optional<String> retrieve(String keyRef) {
            if (!OSDetector.isMac()) {
                return Optional.empty();
            }
            String safeKey = sanitizeIdentifier(keyRef);
            ExecResult res = runCommand(
                    List.of("/usr/bin/security", "find-generic-password", "-a", safeKey, "-s", SERVICE_NAME, "-w"),
                    null, 5
            );
            if (res.exitCode == 0 && !res.stdout.isBlank()) {
                return Optional.of(res.stdout.trim());
            }
            return Optional.empty();
        }

        @Override
        public boolean delete(String keyRef) {
            if (!OSDetector.isMac()) {
                return false;
            }
            String safeKey = sanitizeIdentifier(keyRef);
            ExecResult res = runCommand(
                    List.of("/usr/bin/security", "delete-generic-password", "-a", safeKey, "-s", SERVICE_NAME),
                    null, 5
            );
            return res.exitCode == 0;
        }
    }

    final class WindowsCredentialManagerBackend implements NativeCredentialBackend {
        @Override
        public String backendName() {
            return "Windows Credential Manager";
        }

        @Override
        public boolean isAvailable() {
            if (!OSDetector.isWindows()) {
                return false;
            }
            String probe = "[void][Windows.Security.Credentials.PasswordVault,Windows.Security.Credentials,ContentType=WindowsRuntime]; Write-Output 'OK'";
            ExecResult res = runCommand(List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", probe), null, 6);
            return res.exitCode == 0 && res.stdout.contains("OK");
        }

        @Override
        public boolean store(String keyRef, String secret) {
            if (!OSDetector.isWindows()) {
                return false;
            }
            String safeKey = sanitizeIdentifier(keyRef);
            // Secret is read from standard input, never placed in PowerShell CLI arguments
            String ps = "$sec = [Console]::In.ReadLine(); "
                    + "[void][Windows.Security.Credentials.PasswordVault,Windows.Security.Credentials,ContentType=WindowsRuntime]; "
                    + "$vault = New-Object Windows.Security.Credentials.PasswordVault; "
                    + "try { $old = $vault.Retrieve('" + SERVICE_NAME + "', '" + safeKey + "'); $vault.Remove($old) } catch {}; "
                    + "$cred = New-Object Windows.Security.Credentials.PasswordCredential('" + SERVICE_NAME + "', '" + safeKey + "', $sec); "
                    + "$vault.Add($cred)";
            ExecResult res = runCommand(List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", ps), secret + "\n", 6);
            return res.exitCode == 0;
        }

        @Override
        public Optional<String> retrieve(String keyRef) {
            if (!OSDetector.isWindows()) {
                return Optional.empty();
            }
            String safeKey = sanitizeIdentifier(keyRef);
            String ps = "[void][Windows.Security.Credentials.PasswordVault,Windows.Security.Credentials,ContentType=WindowsRuntime]; "
                    + "$vault = New-Object Windows.Security.Credentials.PasswordVault; "
                    + "$c = $vault.Retrieve('" + SERVICE_NAME + "', '" + safeKey + "'); "
                    + "$c.RetrievePassword(); Write-Output $c.Password";
            ExecResult res = runCommand(List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", ps), null, 6);
            if (res.exitCode == 0 && !res.stdout.isBlank()) {
                return Optional.of(res.stdout.trim());
            }
            return Optional.empty();
        }

        @Override
        public boolean delete(String keyRef) {
            if (!OSDetector.isWindows()) {
                return false;
            }
            String safeKey = sanitizeIdentifier(keyRef);
            String ps = "[void][Windows.Security.Credentials.PasswordVault,Windows.Security.Credentials,ContentType=WindowsRuntime]; "
                    + "$vault = New-Object Windows.Security.Credentials.PasswordVault; "
                    + "$c = $vault.Retrieve('" + SERVICE_NAME + "', '" + safeKey + "'); $vault.Remove($c)";
            return runCommand(List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", ps), null, 6).exitCode == 0;
        }
    }

    final class LinuxSecretServiceBackend implements NativeCredentialBackend {
        @Override
        public String backendName() {
            return "Linux Secret Service (libsecret)";
        }

        @Override
        public boolean isAvailable() {
            if (!OSDetector.isLinux()) {
                return false;
            }
            String dbusAddr = System.getenv("DBUS_SESSION_BUS_ADDRESS");
            if (dbusAddr == null || dbusAddr.isBlank()) {
                return false;
            }
            // Probe secret-tool lookup against an unlocked Secret Service D-Bus session
            ExecResult probe = runCommand(
                    List.of("secret-tool", "lookup", "service", SERVICE_NAME, "account", "__jarvis_probe__"),
                    null, 3
            );
            // secret-tool returns 0 if found or 1 with empty stderr if keyring is unlocked & reachable;
            // if D-Bus / org.freedesktop.secrets is missing or locked headless, stderr reports an error.
            return (probe.exitCode == 0 || probe.exitCode == 1) && probe.stderr.isBlank();
        }

        @Override
        public boolean store(String keyRef, String secret) {
            if (!isAvailable()) {
                return false;
            }
            String safeKey = sanitizeIdentifier(keyRef);
            ExecResult res = runCommand(
                    List.of("secret-tool", "store", "--label=J.A.R.V.I.S (" + safeKey + ")",
                            "service", SERVICE_NAME, "account", safeKey),
                    secret,
                    4
            );
            return res.exitCode == 0;
        }

        @Override
        public Optional<String> retrieve(String keyRef) {
            if (!isAvailable()) {
                return Optional.empty();
            }
            String safeKey = sanitizeIdentifier(keyRef);
            ExecResult res = runCommand(
                    List.of("secret-tool", "lookup", "service", SERVICE_NAME, "account", safeKey),
                    null,
                    4
            );
            if (res.exitCode == 0 && !res.stdout.isBlank()) {
                return Optional.of(res.stdout.trim());
            }
            return Optional.empty();
        }

        @Override
        public boolean delete(String keyRef) {
            if (!isAvailable()) {
                return false;
            }
            String safeKey = sanitizeIdentifier(keyRef);
            return runCommand(
                    List.of("secret-tool", "clear", "service", SERVICE_NAME, "account", safeKey),
                    null,
                    4
            ).exitCode == 0;
        }
    }

    record ExecResult(int exitCode, String stdout, String stderr) {
    }

    static String sanitizeIdentifier(String raw) {
        if (raw == null || raw.isBlank()) {
            return "DEFAULT_KEY";
        }
        return raw.replaceAll("[^a-zA-Z0-9._\\-]", "_");
    }

    static ExecResult runCommand(List<String> command, String stdinPayload, int timeoutSeconds) {
        try {
            Process proc = new ProcessBuilder(command).start();
            if (stdinPayload != null) {
                try (OutputStream os = proc.getOutputStream()) {
                    os.write(stdinPayload.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            } else {
                proc.getOutputStream().close();
            }
            boolean finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return new ExecResult(-1, "", "Timed out");
            }
            String out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String err = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            return new ExecResult(proc.exitValue(), out, err);
        } catch (IOException e) {
            return new ExecResult(-1, "", e.getMessage() == null ? "IOException" : e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ExecResult(-1, "", "Interrupted");
        }
    }
}
