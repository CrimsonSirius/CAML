package org.chs.camlauncher.backend.mod.source;

import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModLoader;
import org.chs.camlauncher.backend.mod.model.ModProjectDetail;
import org.chs.camlauncher.backend.mod.model.ModProjectSummary;
import org.chs.camlauncher.backend.mod.model.ModSearchPage;
import org.chs.camlauncher.backend.mod.model.ModSearchQuery;
import org.chs.camlauncher.backend.mod.model.ModSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 项目详情缓存装饰器：Modrinth 与 CurseForge 共用 TTL/LRU 与 id、slug 别名键。
 */
public final class CachingModSourceClient implements ModSourceClient {
    public static final Duration DEFAULT_TTL = Duration.ofMinutes(5);
    public static final int DEFAULT_MAX_ENTRIES = 64;

    private final ModSourceClient delegate;
    private final long ttlNanos;
    private final int maxEntries;
    private final Object cacheLock = new Object();
    private final LinkedHashMap<String, CachedProject> cache =
            new LinkedHashMap<>(16, 0.75f, true);

    public CachingModSourceClient(ModSourceClient delegate) {
        this(delegate, DEFAULT_TTL, DEFAULT_MAX_ENTRIES);
    }

    public CachingModSourceClient(ModSourceClient delegate, Duration ttl, int maxEntries) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        Duration safeTtl = ttl == null ? Duration.ZERO : ttl;
        if (safeTtl.isNegative()) {
            throw new IllegalArgumentException("ttl must not be negative");
        }
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive");
        }
        this.ttlNanos = safeTtl.isZero() ? 0L : safeTtl.toNanos();
        this.maxEntries = maxEntries;
    }

    private static String cacheKey(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    @Override
    public ModSource source() {
        return delegate.source();
    }

    @Override
    public boolean available() {
        return delegate.available();
    }

    @Override
    public Map<String, String> downloadHeaders() {
        return delegate.downloadHeaders();
    }

    @Override
    public ModSearchPage search(ModSearchQuery query, int offset, int limit)
            throws IOException, InterruptedException {
        return delegate.search(query, offset, limit);
    }

    @Override
    public ModProjectDetail project(String projectId) throws IOException, InterruptedException {
        String lookupKey = cacheKey(projectId);
        if (lookupKey.isEmpty()) {
            return delegate.project(projectId);
        }
        ModProjectDetail cached = cached(lookupKey);
        if (cached != null) {
            return cached;
        }
        ModProjectDetail detail = delegate.project(projectId);
        store(lookupKey, detail);
        ModProjectSummary project = detail.project();
        if (project != null) {
            store(cacheKey(project.projectId()), detail);
            store(cacheKey(project.slug()), detail);
        }
        return detail;
    }

    @Override
    public Map<Path, ModFile> resolveUpdates(List<Path> files, String gameVersion, ModLoader loader)
            throws IOException, InterruptedException {
        return delegate.resolveUpdates(files, gameVersion, loader);
    }

    private ModProjectDetail cached(String key) {
        if (ttlNanos <= 0) {
            return null;
        }
        synchronized (cacheLock) {
            CachedProject cached = cache.get(key);
            if (cached == null) {
                return null;
            }
            if (System.nanoTime() - cached.expiresAtNanos() < 0) {
                return cached.detail();
            }
            cache.remove(key);
            return null;
        }
    }

    private void store(String key, ModProjectDetail detail) {
        if (ttlNanos <= 0 || key == null || key.isBlank() || detail == null) {
            return;
        }
        long expiresAt = System.nanoTime() + ttlNanos;
        synchronized (cacheLock) {
            cache.put(key, new CachedProject(detail, expiresAt));
            while (cache.size() > maxEntries) {
                Iterator<Map.Entry<String, CachedProject>> iterator = cache.entrySet().iterator();
                if (!iterator.hasNext()) {
                    break;
                }
                iterator.next();
                iterator.remove();
            }
        }
    }

    private record CachedProject(ModProjectDetail detail, long expiresAtNanos) {
    }
}
