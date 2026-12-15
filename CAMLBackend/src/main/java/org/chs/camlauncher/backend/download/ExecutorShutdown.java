package org.chs.camlauncher.backend.download;

import java.time.Duration;
import java.util.Collection;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 取消下载 worker 并等待线程池退出的统一流程。
 */
public final class ExecutorShutdown {
    private ExecutorShutdown() {
    }

    public static void cancel(Collection<? extends Future<?>> futures) {
        for (Future<?> future : futures) {
            future.cancel(true);
        }
    }

    /**
     * @return 线程池是否在超时前终止
     */
    public static boolean shutdownNow(
            ExecutorService executor,
            Collection<? extends Future<?>> futures,
            Duration timeout
    ) {
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(futures, "futures");
        Objects.requireNonNull(timeout, "timeout");
        cancel(futures);
        executor.shutdownNow();
        boolean interrupted = false;
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            try {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0 || executor.awaitTermination(remaining, TimeUnit.NANOSECONDS)) {
                    break;
                }
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return executor.isTerminated();
    }
}
