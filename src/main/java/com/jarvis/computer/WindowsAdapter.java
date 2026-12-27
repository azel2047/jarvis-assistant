package com.jarvis.computer;

import com.jarvis.util.OSPlatform;

import java.nio.file.Path;
import java.util.List;

/**
 * Windows 10/11 adapter utilizing PowerShell and Windows process/workstation APIs.
 */
public class WindowsAdapter implements OSAdapter {

    @Override
    public OSPlatform platform() {
        return OSPlatform.WINDOWS;
    }

    @Override
    public CommandOutcome openApplication(String appNameOrPath, List<String> args) {
        String escaped = appNameOrPath.replace("'", "''");
        String ps = (args == null || args.isEmpty())
                ? "Start-Process -FilePath '" + escaped + "'"
                : "Start-Process -FilePath '" + escaped + "' -ArgumentList '" + String.join(" ", args).replace("'", "''") + "'";
        return ProcessRunner.run(List.of("powershell.exe", "-NoProfile", "-Command", ps), 10);
    }

    @Override
    public CommandOutcome openPathOrUrl(String pathOrUrl) {
        String escaped = pathOrUrl.replace("'", "''");
        return ProcessRunner.run(List.of("powershell.exe", "-NoProfile", "-Command", "Start-Process '" + escaped + "'"), 8);
    }

    @Override
    public CommandOutcome setVolumePercent(int percent) {
        int steps = Math.max(0, Math.min(100, percent)) / 2;
        String ps = "$wsh = New-Object -ComObject WScript.Shell; "
                + "1..50 | ForEach-Object { $wsh.SendKeys([char]174) }; "
                + (steps > 0 ? "1.." + steps + " | ForEach-Object { $wsh.SendKeys([char]175) };" : "");
        return ProcessRunner.run(List.of("powershell.exe", "-NoProfile", "-Command", ps), 8);
    }

    @Override
    public int getVolumePercent() {
        return -1;
    }

    @Override
    public CommandOutcome setMuted(boolean muted) {
        String ps = "(New-Object -ComObject WScript.Shell).SendKeys([char]173)";
        return ProcessRunner.run(List.of("powershell.exe", "-NoProfile", "-Command", ps), 5);
    }

    @Override
    public CommandOutcome mediaControl(String action) {
        int keyChar = switch (action.toUpperCase()) {
            case "NEXT" -> 176;
            case "PREVIOUS" -> 177;
            case "PLAY" -> 179;
            case "PAUSE" -> 179;
            default -> 179;
        };
        String ps = "(New-Object -ComObject WScript.Shell).SendKeys([char]" + keyChar + ")";
        return ProcessRunner.run(List.of("powershell.exe", "-NoProfile", "-Command", ps), 5);
    }

    @Override
    public CommandOutcome lockWorkstation() {
        return ProcessRunner.run(List.of("rundll32.exe", "user32.dll,LockWorkStation"), 5);
    }

    @Override
    public String getActiveWindowTitle() {
        String ps = "Add-Type @'\nusing System;\nusing System.Runtime.InteropServices;\nusing System.Text;\n"
                + "public class WinApi { [DllImport(\"user32.dll\")] public static extern IntPtr GetForegroundWindow();"
                + "[DllImport(\"user32.dll\")] public static extern int GetWindowText(IntPtr hWnd, StringBuilder text, int count); }\n'@; "
                + "$sb = New-Object System.Text.StringBuilder 256; [void][WinApi]::GetWindowText([WinApi]::GetForegroundWindow(), $sb, 256); $sb.ToString()";
        CommandOutcome res = ProcessRunner.run(List.of("powershell.exe", "-NoProfile", "-Command", ps), 6);
        return res.success() && !res.stdout().isBlank() ? res.stdout().trim() : "Windows Foreground Application";
    }

    @Override
    public CommandOutcome closeActiveWindow() {
        String ps = "(New-Object -ComObject WScript.Shell).SendKeys('%{F4}')";
        return ProcessRunner.run(List.of("powershell.exe", "-NoProfile", "-Command", ps), 5);
    }

    @Override
    public CommandOutcome captureScreenToFile(Path targetPng) {
        String escaped = targetPng.toAbsolutePath().toString().replace("'", "''");
        String ps = "Add-Type -AssemblyName System.Windows.Forms,System.Drawing; "
                + "$b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds; "
                + "$bmp = New-Object System.Drawing.Bitmap $b.Width, $b.Height; "
                + "$g = [System.Drawing.Graphics]::FromImage($bmp); "
                + "$g.CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size); "
                + "$bmp.Save('" + escaped + "', [System.Drawing.Imaging.ImageFormat]::Png)";
        return ProcessRunner.run(List.of("powershell.exe", "-NoProfile", "-Command", ps), 10);
    }
}
