package com.jarvis.computer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class ProcessRunner {

    private ProcessRunner() {
    }

    static OSAdapter.CommandOutcome run(List<String> command, long timeoutSeconds) {
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            Process proc = pb.start();
            boolean finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return new OSAdapter.CommandOutcome(false, -1, "", "Command timed out after " + timeoutSeconds + "s");
            }
            String out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String err = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            return new OSAdapter.CommandOutcome(proc.exitValue() == 0, proc.exitValue(), out, err);
        } catch (IOException e) {
            return new OSAdapter.CommandOutcome(false, -1, "", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new OSAdapter.CommandOutcome(false, -1, "", "Interrupted");
        }
    }

    static OSAdapter.CommandOutcome spawnDetached(List<String> command) {
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            Process proc = pb.start();
            // Wait 350ms to verify the binary didn't immediately fail with exit code != 0
            boolean exitedImmediately = proc.waitFor(350, TimeUnit.MILLISECONDS);
            if (exitedImmediately && proc.exitValue() != 0) {
                String err = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
                return new OSAdapter.CommandOutcome(false, proc.exitValue(), "", err);
            }
            return new OSAdapter.CommandOutcome(true, 0, "Launched PID " + proc.pid(), "");
        } catch (IOException e) {
            return new OSAdapter.CommandOutcome(false, -1, "", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new OSAdapter.CommandOutcome(false, -1, "", "Interrupted");
        }
    }
}
