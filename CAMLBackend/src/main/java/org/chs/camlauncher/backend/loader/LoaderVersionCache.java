package org.chs.camlauncher.backend.loader;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * 加载器版本列表的内存缓存；下载源变化时整体失效。
 */
public final class LoaderVersionCache {
    public static final Duration DEFAULT_TTL = Duration.ofMinutes(5);
    private final Duration ttl;
    private final Clock clock;
    private final ConcurrentHashMap<Key, Entry<?>> entries = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();
    private volatile long activeRevision;
    private long nextSequence;
    public LoaderVersionCache() {
        this(DEFAULT_TTL, Clock.systemUTC());
    }

    LoaderVersionCache(Duration ttl, Clock clock) {
        this.ttl = Objects.requireNonNull(ttl, "ttl");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must not be negative");
        }
    }

    @SuppressWarnings("unchecked")
    public <T> List<T> get(Kind kind, String gameVersion, LoaderSupplier<T> supplier)
            throws IOException, InterruptedException {
        return get(kind, gameVersion, activeRevision, supplier);
    }

    @SuppressWarnings("unchecked")
    public <T> List<T> get(Kind kind, String gameVersion, long sourceRevision,
                           LoaderSupplier<T> supplier)
            throws IOException, InterruptedException {
        return get(kind, gameVersion, sourceRevision, () -> true, supplier);
    }

    @SuppressWarnings("unchecked")
    public <T> List<T> get(Kind kind, String gameVersion, long sourceRevision,
                           BooleanSupplier sourceCurrent, LoaderSupplier<T> supplier)
            throws IOException, InterruptedException {
        Objects.requireNonNull(sourceCurrent, "sourceCurrent");
        LoaderSupplier<T> actualSupplier = Objects.requireNonNull(supplier, "supplier");
        Key key = new Key(Objects.requireNonNull(kind, "kind"),
                Objects.requireNonNull(gameVersion, "gameVersion"), sourceRevision);
        boolean cacheable;
        long requestSequence = 0L;
        synchronized (writeLock) {
            if (activeRevision != sourceRevision || !sourceCurrent.getAsBoolean()) {
                cacheable = false;
            } else {
                Instant now = clock.instant();
                Entry<?> cached = entries.get(key);
                if (cached != null && now.isBefore(cached.expiresAt())) {
                    return (List<T>) cached.versions();
                }
                cacheable = true;
                requestSequence = ++nextSequence;
            }
        }

        List<T> versions = List.copyOf(
                Objects.requireNonNull(actualSupplier.get(), "versions"));
        if (cacheable) {
            synchronized (writeLock) {
                if (activeRevision == sourceRevision && sourceCurrent.getAsBoolean()) {
                    Entry<?> cached = entries.get(key);
                    if (cached == null || requestSequence > cached.successfulSequence()) {
                        entries.put(key, new Entry<>(
                                versions, clock.instant().plus(ttl), requestSequence));
                    }
                }
            }
        }
        return versions;
    }

    public void invalidateAll() {
        synchronized (writeLock) {
            activeRevision++;
            entries.clear();
        }
    }

    public enum Kind {
        FABRIC_LOADER,
        FABRIC_API,
        QUILT_LOADER,
        QUILT_API,
        FORGE,
        NEOFORGE,
        OPTIFINE
    }

    @FunctionalInterface
    public interface LoaderSupplier<T> {
        List<T> get() throws IOException, InterruptedException;
    }

    private record Key(Kind kind, String gameVersion, long sourceRevision) {
    }

    private record Entry<T>(List<T> versions, Instant expiresAt, long successfulSequence) {
    }
}
