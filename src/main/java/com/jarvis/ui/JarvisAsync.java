package com.jarvis.ui;

import javafx.application.Platform;
import javafx.concurrent.Task;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Executes background tasks using JavaFX Task off the JavaFX Application Thread
 * and marshals completion callbacks safely back to the UI thread.
 */
public final class JarvisAsync {

    private static final ExecutorService BG_POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "jarvis-fx-worker");
        t.setDaemon(true);
        return t;
    });

    private JarvisAsync() {
    }

    public static <T> Task<T> run(Callable<T> work, Consumer<T> onSuccess, Consumer<Throwable> onError) {
        Task<T> task = new Task<>() {
            @Override
            protected T call() throws Exception {
                return work.call();
            }
        };
        task.setOnSucceeded(e -> {
            if (onSuccess != null) {
                onSuccess.accept(task.getValue());
            }
        });
        task.setOnFailed(e -> {
            if (onError != null) {
                onError.accept(task.getException());
            }
        });
        BG_POOL.submit(task);
        return task;
    }

    public static void ui(Runnable action) {
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }
}
