package org.chs.camlauncher.backend.download;

import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadPolicyStoreTest {
    private static final URI MANIFEST = URI.create(
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");

    @Test
    void initialPolicyStartsAtRevisionZero() {
        DownloadPolicy initial = new DownloadPolicy(
                4, 10, 2, 4, DownloadSourceMode.CUSTOM, "  https://example.invalid/api  ");
        DownloadPolicyStore store = new DownloadPolicyStore(initial);

        DownloadTaskSnapshot snapshot = store.capture();

        assertEquals(0, snapshot.sourceRevision());
        assertEquals(initial, snapshot.policy());
        assertEquals(DownloadSourceMode.CUSTOM, snapshot.sources().mode());
        assertEquals("https://example.invalid/api", snapshot.sources().customApi());
        assertEquals("https://example.invalid/api", snapshot.sources().mirrorApiRoot());
        assertThrows(NullPointerException.class, () -> new DownloadPolicyStore(null));
    }

    @Test
    void sourceChangesBumpRevisionAndKeepOldSnapshots() {
        DownloadPolicyStore store = new DownloadPolicyStore(DownloadPolicy.defaults());
        DownloadTaskSnapshot initial = store.capture();

        store.publish(initial.policy().withSource(DownloadSourceMode.MIRROR, ""));
        DownloadTaskSnapshot mirror = store.capture();
        assertEquals(1, mirror.sourceRevision());
        assertEquals(DownloadSourceMode.MIRROR, mirror.sources().mode());
        assertEquals(DownloadSourceMode.OFFICIAL, initial.sources().mode());
        assertEquals(0, initial.sourceRevision());

        store.publish(mirror.policy().withSource(DownloadSourceMode.OFFICIAL, ""));
        DownloadTaskSnapshot backToOfficial = store.capture();
        assertEquals(2, backToOfficial.sourceRevision());
        assertEquals(DownloadSourceMode.OFFICIAL, backToOfficial.sources().mode());

        DownloadTaskSnapshot custom = publishAndCapture(store,
                backToOfficial.policy().withSource(
                        DownloadSourceMode.CUSTOM, "  https://mirror.example/  "));
        assertEquals(3, custom.sourceRevision());
        assertEquals("https://mirror.example/", custom.sources().customApi());
        assertEquals("https://mirror.example", custom.sources().mirrorRoot());

        DownloadTaskSnapshot sameCustom = publishAndCapture(store,
                custom.policy().withConcurrency(5));
        assertEquals(3, sameCustom.sourceRevision());
        assertSame(custom.sources(), sameCustom.sources());
        assertEquals(5, sameCustom.concurrency());

        DownloadTaskSnapshot changedLimits = publishAndCapture(store,
                sameCustom.policy().withArchiveLimits(20, 3, 6));
        assertEquals(3, changedLimits.sourceRevision());
        assertSame(custom.sources(), changedLimits.sources());
        assertEquals(20, changedLimits.policy().archiveMaxEntries());

        DownloadTaskSnapshot repeated = publishAndCapture(store, changedLimits.policy());
        assertEquals(3, repeated.sourceRevision());
        assertSame(custom.sources(), repeated.sources());

        DownloadTaskSnapshot normalizedCustom = publishAndCapture(store,
                repeated.policy().withSource(
                        DownloadSourceMode.CUSTOM, "https://mirror.example/"));
        assertEquals(3, normalizedCustom.sourceRevision());
        assertSame(custom.sources(), normalizedCustom.sources());

        DownloadTaskSnapshot otherCustom = publishAndCapture(store,
                normalizedCustom.policy().withSource(
                        DownloadSourceMode.CUSTOM, "https://other.example/"));
        assertEquals(4, otherCustom.sourceRevision());

        DownloadTaskSnapshot backToMirror = publishAndCapture(store,
                otherCustom.policy().withSource(
                        DownloadSourceMode.CUSTOM, "https://mirror.example/"));
        assertEquals(5, backToMirror.sourceRevision());
        assertEquals("https://mirror.example/", backToMirror.sources().customApi());
    }

    @Test
    void equivalentCustomSourceTrailingSlashReusesSnapshot() {
        DownloadPolicy withoutSlash = DownloadPolicy.defaults().withSource(
                DownloadSourceMode.CUSTOM, "https://mirror.example");
        DownloadPolicyStore store = new DownloadPolicyStore(withoutSlash);
        DownloadTaskSnapshot initial = store.capture();

        store.publish(withoutSlash.withSource(
                DownloadSourceMode.CUSTOM, "https://mirror.example/"));
        DownloadTaskSnapshot withSlash = store.capture();

        assertEquals(0, withSlash.sourceRevision());
        assertSame(initial.sources(), withSlash.sources());
        assertEquals("https://mirror.example/", withSlash.policy().customDownloadApi());
        assertEquals(
                initial.sources().candidates(MANIFEST),
                withSlash.sources().candidates(MANIFEST));

        store.publish(withSlash.policy().withSource(
                DownloadSourceMode.CUSTOM, "  https://mirror.example/  "));
        DownloadTaskSnapshot repeated = store.capture();
        assertEquals(0, repeated.sourceRevision());
        assertSame(initial.sources(), repeated.sources());
    }

    @Test
    void concurrentPublishAndCaptureSeeConsistentSnapshots() throws Exception {
        DownloadPolicy first = new DownloadPolicy(
                1, 11, 1, 3, DownloadSourceMode.OFFICIAL, "");
        DownloadPolicy second = new DownloadPolicy(
                2, 22, 2, 4, DownloadSourceMode.MIRROR, "");
        DownloadPolicyStore store = new DownloadPolicyStore(first);

        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch readerStarted = new CountDownLatch(1);
        CountDownLatch readerCaptured = new CountDownLatch(1);
        AtomicBoolean done = new AtomicBoolean();
        AtomicInteger captures = new AtomicInteger();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> writer = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                assertTrue(readerStarted.await(5, TimeUnit.SECONDS));
                assertTrue(readerCaptured.await(5, TimeUnit.SECONDS));
                for (int index = 0; index < 500; index++) {
                    store.publish(index % 2 == 0 ? second : first);
                }
                done.set(true);
                return null;
            });
            Future<?> reader = executor.submit(() -> {
                readerStarted.countDown();
                start.await(5, TimeUnit.SECONDS);
                long previousRevision = -1;
                do {
                    DownloadTaskSnapshot snapshot = store.capture();
                    int count = captures.incrementAndGet();
                    if (count == 1) {
                        readerCaptured.countDown();
                    }
                    assertConsistent(snapshot);
                    assertTrue(snapshot.sourceRevision() >= previousRevision);
                    previousRevision = snapshot.sourceRevision();
                } while (!done.get());
                return null;
            });
            start.countDown();
            writer.get(30, TimeUnit.SECONDS);
            reader.get(30, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        DownloadTaskSnapshot finalSnapshot = store.capture();
        assertTrue(captures.get() > 0);
        assertConsistent(finalSnapshot);
        assertEquals(500, finalSnapshot.sourceRevision());
        assertEquals(DownloadSourceMode.OFFICIAL, finalSnapshot.sources().mode());
        assertEquals(first, finalSnapshot.policy());
    }

    private static DownloadTaskSnapshot publishAndCapture(DownloadPolicyStore store,
            DownloadPolicy policy) {
        store.publish(policy);
        return store.capture();
    }

    private static void assertConsistent(DownloadTaskSnapshot snapshot) {
        DownloadPolicy policy = snapshot.policy();
        assertEquals(policy.sourceMode(), snapshot.sources().mode());
        assertEquals(policy.customDownloadApi(), snapshot.sources().customApi());
        if (policy.sourceMode() == DownloadSourceMode.OFFICIAL) {
            assertEquals(1, snapshot.concurrency());
            assertEquals(11, policy.archiveMaxEntries());
            assertEquals(1, policy.archiveMaxEntryMiB());
            assertEquals(3, policy.archiveMaxTotalMiB());
            assertEquals(
                    MANIFEST.toString(),
                    snapshot.sources().candidates(MANIFEST).getFirst().toString());
        } else {
            assertEquals(DownloadSourceMode.MIRROR, policy.sourceMode());
            assertEquals(2, snapshot.concurrency());
            assertEquals(22, policy.archiveMaxEntries());
            assertEquals(2, policy.archiveMaxEntryMiB());
            assertEquals(4, policy.archiveMaxTotalMiB());
            assertEquals(
                    List.of("https://bmclapi2.bangbang93.com/mc/game/version_manifest_v2.json",
                            MANIFEST.toString()),
                    snapshot.sources().candidates(MANIFEST).stream().map(URI::toString).toList());
        }
    }
}
