package com.jarvis.computer;

import com.jarvis.core.TaskCancellation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ProcessRunnerCancellationTest {
    @TempDir Path tempDir;

    @Test
    void drainsBothPipesConcurrentlyAndBoundsRetainedOutput() {
        assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
            var result = ProcessRunner.run(command("output"), 10);
            assertTrue(result.success(), result.stderr());
            assertEquals(1024 * 1024, result.stdout().length());
            assertEquals(1024 * 1024, result.stderr().length());
        });
    }

    @Test
    void cancellationKillsOnlyOwnedProcessAndItsChild() throws Exception {
        Path parentPid = tempDir.resolve("parent.pid");
        Path childPid = tempDir.resolve("child.pid");
        CompletableFuture<TaskCancellation> scopeReady = new CompletableFuture<>();
        CompletableFuture<Throwable> result = new CompletableFuture<>();
        Process unrelated = new ProcessBuilder(command("sleep")).start();
        Thread worker = Thread.ofPlatform().daemon().start(() -> {
            try (TaskCancellation scope = new TaskCancellation()) {
                scopeReady.complete(scope);
                try {
                    ProcessRunner.run(command("tree", parentPid.toString(), childPid.toString()), 30);
                    result.complete(null);
                } catch (Throwable e) {
                    result.complete(e);
                }
            }
        });
        TaskCancellation scope = scopeReady.get(2, TimeUnit.SECONDS);
        long parent = -1;
        long child = -1;
        try {
            parent = awaitPid(parentPid);
            child = awaitPid(childPid);
            scope.cancel();
            assertInstanceOf(CancellationException.class, result.get(5, TimeUnit.SECONDS));
            awaitExit(parent);
            awaitExit(child);
            assertTrue(unrelated.isAlive());
        } finally {
            scope.cancel();
            worker.join(5000);
            stop(parent);
            stop(child);
            unrelated.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
        assertFalse(worker.isAlive());
    }

    @Test
    void timeoutKillsOwnedProcessTree() throws Exception {
        Path parentPid = tempDir.resolve("timeout-parent.pid");
        Path childPid = tempDir.resolve("timeout-child.pid");
        long parent = -1;
        long child = -1;
        try {
            var result = ProcessRunner.run(command("tree", parentPid.toString(), childPid.toString()), 3);
            parent = awaitPid(parentPid);
            child = awaitPid(childPid);
            assertFalse(result.success());
            assertTrue(result.stderr().contains("timed out"));
            awaitExit(parent);
            awaitExit(child);
        } finally {
            stop(parent);
            stop(child);
        }
    }

    private static List<String> command(String... args) {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), Child.class.getName()));
        command.addAll(List.of(args));
        return command;
    }

    private static long awaitPid(Path file) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (Files.exists(file)) {
                String value = Files.readString(file);
                if (!value.isBlank()) return Long.parseLong(value);
            }
            Thread.sleep(20);
        }
        fail("Child did not publish its PID");
        return -1;
    }

    private static void awaitExit(long pid) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "Process still alive: " + pid);
    }

    private static void stop(long pid) {
        if (pid > 0) ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
    }

    public static class Child {
        public static void main(String[] args) throws Exception {
            switch (args[0]) {
                case "output" -> {
                    byte[] block = new byte[8192];
                    java.util.Arrays.fill(block, (byte) 'x');
                    for (int i = 0; i < 256; i++) {
                        System.out.write(block);
                        System.err.write(block);
                    }
                }
                case "tree" -> {
                    Files.writeString(Path.of(args[1]), Long.toString(ProcessHandle.current().pid()));
                    Process child = new ProcessBuilder(command("sleep")).start();
                    Files.writeString(Path.of(args[2]), Long.toString(child.pid()));
                    child.waitFor();
                }
                default -> Thread.sleep(60_000);
            }
        }
    }
}
