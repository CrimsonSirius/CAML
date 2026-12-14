package org.chs.camlauncher.front.task;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 只接受最新一次异步结果的代次守卫。
 *
 * <p>使用方在发起请求时取得 token，在回调中通过 {@link #isCurrent(long)} 或
 * {@link #accept(long, Consumer)} 判断结果是否仍属于最新请求。</p>
 */
public final class GenerationGuard {
    private final AtomicLong generation = new AtomicLong();

    public long next() {
        return generation.incrementAndGet();
    }

    public long current() {
        return generation.get();
    }

    public boolean isCurrent(long candidate) {
        return generation.get() == candidate;
    }

    public void invalidate() {
        generation.incrementAndGet();
    }

    public <T> Consumer<T> accept(long candidate, Consumer<T> callback) {
        Objects.requireNonNull(callback, "callback");
        return value -> {
            if (isCurrent(candidate)) {
                callback.accept(value);
            }
        };
    }

    public Runnable accept(long candidate, Runnable callback) {
        Objects.requireNonNull(callback, "callback");
        return () -> {
            if (isCurrent(candidate)) {
                callback.run();
            }
        };
    }
}
