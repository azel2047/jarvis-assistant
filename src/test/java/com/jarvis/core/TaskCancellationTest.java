package com.jarvis.core;

import org.junit.jupiter.api.Test;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class TaskCancellationTest {
    @Test void cancellationClosesResourcesAndDoesNotLeakIntoNextTask() {
        AtomicBoolean closed = new AtomicBoolean();
        try (TaskCancellation task = new TaskCancellation();
             var registration = TaskCancellation.onCancel(() -> closed.set(true))) {
            task.cancel();
            assertTrue(closed.get());
            assertThrows(CancellationException.class, TaskCancellation::check);
        }
        assertFalse(Thread.currentThread().isInterrupted());
        try (TaskCancellation ignored = new TaskCancellation()) {
            assertDoesNotThrow(TaskCancellation::check);
        }
    }

    @Test void unregisteredResourcesAreNotCancelled() {
        AtomicBoolean closed = new AtomicBoolean();
        try (TaskCancellation task = new TaskCancellation()) {
            TaskCancellation.onCancel(() -> closed.set(true)).close();
            task.cancel();
            assertFalse(closed.get());
        }
    }

    @Test void cancelAfterCloseDoesNotInterruptReusedWorker() {
        TaskCancellation task = new TaskCancellation();
        task.close();
        task.cancel();
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test void lateResourceIsClosedImmediately() {
        AtomicBoolean closed = new AtomicBoolean();
        try (TaskCancellation task = new TaskCancellation()) {
            task.cancel();
            assertThrows(CancellationException.class,
                    () -> TaskCancellation.onCancel(() -> closed.set(true)));
            assertTrue(closed.get());
        }
    }
}
