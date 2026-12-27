package com.jarvis.computer;

import com.jarvis.core.TaskCancellation;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class ProcessRunner {

    private ProcessRunner() {
    }

    static OSAdapter.CommandOutcome run(List<String> command, long timeoutSeconds) {
        TaskCancellation.check();
        Process proc = null;
        var readers = Executors.newVirtualThreadPerTaskExecutor();
        try {
            proc = new ProcessBuilder(command).start();
            Process owned = proc;
            try (TaskCancellation.Registration registration = TaskCancellation.onCancel(() -> destroyTree(owned))) {
                TaskCancellation.check();
                proc.getOutputStream().close();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.max(1, timeoutSeconds));
                var stdout = readers.submit(() -> collect(owned.getInputStream()));
                var stderr = readers.submit(() -> collect(owned.getErrorStream()));
                if (!proc.waitFor(Math.max(1, timeoutSeconds), TimeUnit.SECONDS)) {
                    throw new TimeoutException();
                }
                String out = stdout.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                String err = stderr.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                TaskCancellation.check();
                return new OSAdapter.CommandOutcome(proc.exitValue() == 0, proc.exitValue(), out, err);
            }
        } catch (TimeoutException e) {
            if (proc != null) destroyTree(proc);
            TaskCancellation.check();
            return new OSAdapter.CommandOutcome(false, -1, "", "Command timed out after " + timeoutSeconds + "s");
        } catch (IOException | ExecutionException e) {
            TaskCancellation.check();
            return new OSAdapter.CommandOutcome(false, -1, "", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            return new OSAdapter.CommandOutcome(false, -1, "", "Interrupted");
        } finally {
            if (proc != null) {
                if (proc.isAlive()) destroyTree(proc);
                close(proc.getInputStream());
                close(proc.getErrorStream());
                try { proc.getOutputStream().close(); } catch (IOException ignored) { }
            }
            readers.shutdownNow();
        }
    }

    static OSAdapter.CommandOutcome spawnDetached(List<String> command) {
        TaskCancellation.check();
        Process proc = null;
        boolean launched = false;
        try {
            proc = new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            Process owned = proc;
            try (TaskCancellation.Registration registration = TaskCancellation.onCancel(() -> destroyTree(owned))) {
                proc.getOutputStream().close();
                // Wait 350ms to verify the binary didn't immediately fail with exit code != 0
                boolean exitedImmediately = proc.waitFor(350, TimeUnit.MILLISECONDS);
                TaskCancellation.check();
                if (exitedImmediately && proc.exitValue() != 0) {
                    return new OSAdapter.CommandOutcome(false, proc.exitValue(), "", "Process exited with code " + proc.exitValue());
                }
                launched = true;
                return new OSAdapter.CommandOutcome(true, 0, "Launched PID " + proc.pid(), "");
            }
        } catch (IOException e) {
            TaskCancellation.check();
            return new OSAdapter.CommandOutcome(false, -1, "", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            TaskCancellation.check();
            return new OSAdapter.CommandOutcome(false, -1, "", "Interrupted");
        } finally {
            if (proc != null && !launched) destroyTree(proc);
        }
    }

    private static String collect(InputStream stream) throws IOException {
        // ponytail: retain 1 MiB per stream; use a file sink if full command logs become necessary.
        int limit = 1024 * 1024;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = stream.read(buffer)) != -1) {
            output.write(buffer, 0, Math.min(count, limit - output.size()));
        }
        return output.toString(StandardCharsets.UTF_8);
    }

    private static void destroyTree(Process process) {
        List<ProcessHandle> descendants = process.descendants().toList();
        for (int i = descendants.size() - 1; i >= 0; i--) {
            descendants.get(i).destroyForcibly();
        }
        process.destroyForcibly();
    }

    private static void close(InputStream stream) {
        try { stream.close(); } catch (IOException ignored) { }
    }
}
