package org.chs.camlauncher.backend.loader;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoaderVersionCacheTest {
    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void reusesCachedVersionsForSameLoaderAndGameVersion() throws Exception {
        LoaderVersionCache cache = new LoaderVersionCache(Duration.ofMinutes(5), CLOCK);
        AtomicInteger calls = new AtomicInteger();

        List<String> first = cache.get(LoaderVersionCache.Kind.FORGE, "1.21.1", () -> {
            calls.incrementAndGet();
            return List.of("47.4.0");
        });
        List<String> second = cache.get(LoaderVersionCache.Kind.FORGE, "1.21.1", () -> {
            calls.incrementAndGet();
            return List.of("47.4.0");
        });

        assertEquals(List.of("47.4.0"), first);
        assertEquals(first, second);
        assertEquals(1, calls.get());
    }

    @Test
    void separatesLoaderKindsAndGameVersions() throws Exception {
        LoaderVersionCache cache = new LoaderVersionCache(Duration.ofMinutes(5), CLOCK);
        AtomicInteger calls = new AtomicInteger();

        cache.get(LoaderVersionCache.Kind.FORGE, "1.21.1", () -> {
            calls.incrementAndGet();
            return List.of("forge");
        });
        cache.get(LoaderVersionCache.Kind.NEOFORGE, "1.21.1", () -> {
            calls.incrementAndGet();
            return List.of("neoforge");
        });
        cache.get(LoaderVersionCache.Kind.FORGE, "1.20.1", () -> {
            calls.incrementAndGet();
            return List.of("old-forge");
        });

        assertEquals(3, calls.get());
    }

    @Test
    void invalidateAllForcesNextFetch() throws Exception {
        LoaderVersionCache cache = new LoaderVersionCache(Duration.ofMinutes(5), CLOCK);
        AtomicInteger calls = new AtomicInteger();

        cache.get(LoaderVersionCache.Kind.OPTIFINE, "1.20.1", () -> {
            calls.incrementAndGet();
            return List.of("HD_U_I6");
        });
        cache.invalidateAll();
        cache.get(LoaderVersionCache.Kind.OPTIFINE, "1.20.1", () -> {
            calls.incrementAndGet();
            return List.of("HD_U_I7");
        });

        assertEquals(2, calls.get());
    }

    @Test
    void expiresEntriesAfterTtl() throws Exception {
        LoaderVersionCache cache = new LoaderVersionCache(Duration.ZERO, CLOCK);
        AtomicInteger calls = new AtomicInteger();

        cache.get(LoaderVersionCache.Kind.FABRIC_LOADER, "1.21.1", () -> {
            calls.incrementAndGet();
            return List.of("0.16.0");
        });
        cache.get(LoaderVersionCache.Kind.FABRIC_LOADER, "1.21.1", () -> {
            calls.incrementAndGet();
            return List.of("0.16.1");
        });

        assertEquals(2, calls.get());
    }

    @Test
    void separatesSourceRevisionsAndKeepsSameRevisionAcrossKinds() throws Exception {
        LoaderVersionCache cache = new LoaderVersionCache(Duration.ofMinutes(5), CLOCK);
        AtomicInteger calls = new AtomicInteger();

        List<String> revisionZero = cache.get(LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
            calls.incrementAndGet();
            return List.of("forge-a");
        });
        List<String> revisionOne = cache.get(LoaderVersionCache.Kind.FORGE, "1.21.1", 1L, () -> {
            calls.incrementAndGet();
            return List.of("forge-b");
        });
        List<String> cachedZero = cache.get(LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
            calls.incrementAndGet();
            return List.of("miss");
        });
        List<String> neoForge = cache.get(LoaderVersionCache.Kind.NEOFORGE, "1.21.1", 0L, () -> {
            calls.incrementAndGet();
            return List.of("neoforge-a");
        });

        assertEquals(List.of("forge-a"), revisionZero);
        assertEquals(List.of("forge-b"), revisionOne);
        assertEquals(List.of("forge-a"), cachedZero);
        assertEquals(List.of("neoforge-a"), neoForge);
        assertEquals(3, calls.get());
    }

    @Test
    void staleInFlightFetchDoesNotWriteBackAfterInvalidation() throws Exception {
        LoaderVersionCache cache = new LoaderVersionCache(Duration.ofMinutes(5), CLOCK);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<List<String>> old = executor.submit(() -> cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
                        calls.incrementAndGet();
                        started.countDown();
                        release.await(5, TimeUnit.SECONDS);
                        return List.of("old");
                    }));
            assertTrue(started.await(5, TimeUnit.SECONDS), "旧请求未进入 supplier");

            cache.invalidateAll();
            assertEquals(List.of("new"), cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 1L, () -> {
                        calls.incrementAndGet();
                        return List.of("new");
                    }));
            release.countDown();
            assertEquals(List.of("old"), old.get(5, TimeUnit.SECONDS));

            assertEquals(List.of("new"), cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 1L, () -> {
                        calls.incrementAndGet();
                        return List.of("unexpected");
                    }));
            assertEquals(List.of("fresh"), cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
                        calls.incrementAndGet();
                        return List.of("fresh");
                    }));
            assertEquals(3, calls.get());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void staleRevisionStartedAfterInvalidationDoesNotPopulateCache() throws Exception {
        LoaderVersionCache cache = new LoaderVersionCache(Duration.ofMinutes(5), CLOCK);
        AtomicInteger calls = new AtomicInteger();

        cache.invalidateAll();
        List<String> first = cache.get(LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
            calls.incrementAndGet();
            return List.of("stale");
        });
        List<String> second = cache.get(LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
            calls.incrementAndGet();
            return List.of("fresh");
        });

        assertEquals(List.of("stale"), first);
        assertEquals(List.of("fresh"), second);
        assertEquals(2, calls.get(), "失效后的旧代次请求不得写入或命中缓存");
    }

    @Test
    void sameKeyLateLoaderResponseCannotOverwriteNewerResult() throws Exception {
        LoaderVersionCache cache = new LoaderVersionCache(Duration.ofMinutes(5), CLOCK);
        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<List<String>> slow = executor.submit(() -> cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
                        calls.incrementAndGet();
                        slowStarted.countDown();
                        releaseSlow.await(5, TimeUnit.SECONDS);
                        return List.of("47.1.0");
                    }));
            assertTrue(slowStarted.await(5, TimeUnit.SECONDS), "旧请求未进入 supplier");

            assertEquals(List.of("47.2.0"), cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
                        calls.incrementAndGet();
                        return List.of("47.2.0");
                    }));
            releaseSlow.countDown();
            assertEquals(List.of("47.1.0"), slow.get(5, TimeUnit.SECONDS));

            assertEquals(List.of("47.2.0"), cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
                        calls.incrementAndGet();
                        return List.of("unexpected");
                    }));
            assertEquals(2, calls.get());
        } finally {
            releaseSlow.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void requestOrderingIsScopedToCacheKey() throws Exception {
        LoaderVersionCache cache = new LoaderVersionCache(Duration.ofMinutes(5), CLOCK);
        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<List<String>> slow = executor.submit(() -> cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
                        slowStarted.countDown();
                        releaseSlow.await(5, TimeUnit.SECONDS);
                        return List.of("forge-1.21.1");
                    }));
            assertTrue(slowStarted.await(5, TimeUnit.SECONDS), "旧请求未进入 supplier");

            assertEquals(List.of("neoforge-1.21.1"), cache.get(
                    LoaderVersionCache.Kind.NEOFORGE, "1.21.1", 0L,
                    () -> List.of("neoforge-1.21.1")));
            assertEquals(List.of("forge-1.20.1"), cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.20.1", 0L,
                    () -> List.of("forge-1.20.1")));

            releaseSlow.countDown();
            assertEquals(List.of("forge-1.21.1"), slow.get(5, TimeUnit.SECONDS));
            assertEquals(List.of("forge-1.21.1"), cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 0L,
                    () -> List.of("unexpected")));
        } finally {
            releaseSlow.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void failedNewerRequestDoesNotBlockEarlierSuccessfulResult() throws Exception {
        LoaderVersionCache cache = new LoaderVersionCache(Duration.ofMinutes(5), CLOCK);
        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<List<String>> slow = executor.submit(() -> cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
                        slowStarted.countDown();
                        releaseSlow.await(5, TimeUnit.SECONDS);
                        return List.of("47.1.0");
                    }));
            assertTrue(slowStarted.await(5, TimeUnit.SECONDS), "旧请求未进入 supplier");

            assertThrows(IOException.class, () -> cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 0L, () -> {
                        throw new IOException("newer request failed");
                    }));
            releaseSlow.countDown();
            assertEquals(List.of("47.1.0"), slow.get(5, TimeUnit.SECONDS));

            assertEquals(List.of("47.1.0"), cache.get(
                    LoaderVersionCache.Kind.FORGE, "1.21.1", 0L,
                    () -> List.of("unexpected")));
        } finally {
            releaseSlow.countDown();
            executor.shutdownNow();
        }
    }
}
