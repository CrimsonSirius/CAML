package org.chs.camlauncher.front.viewmodel.settings;

import javafx.application.Platform;
import org.chs.camlauncher.backend.system.SystemMemoryInfo;
import org.chs.camlauncher.front.model.FrontendServices;

import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 设置页的系统内存轮询与监听者通知。
 */
final class SettingsMemoryMonitor {
    private final FrontendServices services;
    private final ScheduledExecutorService executor =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "caml-memory-monitor");
                thread.setDaemon(true);
                return thread;
            });

    private volatile Consumer<SystemMemoryInfo> onSystemMemoryUpdated;
    private Object owner;
    private ScheduledFuture<?> future;

    SettingsMemoryMonitor(FrontendServices services) {
        this.services = Objects.requireNonNull(services, "services");
    }

    void setOnSystemMemoryUpdated(Consumer<SystemMemoryInfo> listener) {
        onSystemMemoryUpdated = listener;
    }

    void clearOnSystemMemoryUpdated(Consumer<SystemMemoryInfo> listener) {
        if (onSystemMemoryUpdated == listener) {
            onSystemMemoryUpdated = null;
        }
    }

    synchronized void start(Object owner) {
        this.owner = owner;
        if (future != null && !future.isCancelled()) {
            return;
        }
        future = executor.scheduleAtFixedRate(() -> {
            SystemMemoryInfo memory = services.settings().systemMemory();
            Consumer<SystemMemoryInfo> current = onSystemMemoryUpdated;
            if (current != null) {
                Platform.runLater(() -> current.accept(memory));
            }
        }, 0, 500, TimeUnit.MILLISECONDS);
    }

    synchronized void stop() {
        owner = null;
        stopInternal();
    }

    synchronized void stop(Object owner) {
        if (this.owner != owner) {
            return;
        }
        this.owner = null;
        stopInternal();
    }

    private void stopInternal() {
        if (future != null) {
            future.cancel(false);
            future = null;
        }
    }

    void shutdown() {
        stop();
        executor.shutdownNow();
    }
}
