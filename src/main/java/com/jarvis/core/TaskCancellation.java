package com.jarvis.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/** Cancellation scope for resources owned by one assistant turn. */
public final class TaskCancellation implements AutoCloseable {
    private static final ThreadLocal<TaskCancellation> CURRENT = new ThreadLocal<>();
    private final Thread owner = Thread.currentThread();
    private final List<Runnable> callbacks = new ArrayList<>();
    private volatile boolean cancelled;
    private boolean closed;

    public TaskCancellation() {
        if (CURRENT.get() != null) {
            throw new IllegalStateException("An assistant task is already running on this thread");
        }
        CURRENT.set(this);
    }

    public boolean isCancelled() { return cancelled; }

    public static void check() {
        TaskCancellation scope = CURRENT.get();
        if (Thread.currentThread().isInterrupted() || (scope != null && scope.cancelled)) {
            throw new CancellationException("Task cancelled");
        }
    }

    public interface Registration extends AutoCloseable {
        @Override void close();
    }

    public static Registration onCancel(Runnable callback) {
        TaskCancellation scope = CURRENT.get();
        if (scope == null) {
            return () -> { };
        }
        synchronized (scope) {
            if (!scope.cancelled) {
                scope.callbacks.add(callback);
                return () -> { synchronized (scope) { scope.callbacks.remove(callback); } };
            }
        }
        callback.run();
        check();
        return () -> { };
    }

    public void cancel() {
        List<Runnable> pending;
        synchronized (this) {
            if (cancelled || closed) return;
            cancelled = true;
            pending = List.copyOf(callbacks);
            owner.interrupt();
        }
        for (Runnable callback : pending) {
            try { callback.run(); } catch (RuntimeException ignored) { }
        }
    }

    @Override
    public void close() {
        synchronized (this) { closed = true; callbacks.clear(); }
        CURRENT.remove();
        // Do not leak a task's interrupt into a pooled worker's next job.
        if (cancelled) Thread.interrupted();
    }
}
