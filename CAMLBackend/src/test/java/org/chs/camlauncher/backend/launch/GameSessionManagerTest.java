package org.chs.camlauncher.backend.launch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameSessionManagerTest {
    @TempDir
    Path gameDirectory;

    @Test
    void allowsDifferentInstancesAndRejectsSameInstance() {
        GameSessionManager manager = new GameSessionManager();

        GameSessionManager.Session first = manager.begin("1.21.4", gameDirectory).orElseThrow();
        GameSessionManager.Session second = manager.begin("1.20.1", gameDirectory).orElseThrow();

        assertNotEquals(first.sessionId(), second.sessionId());
        assertTrue(manager.active(first.sessionId()).isPresent());
        assertTrue(manager.active(second.sessionId()).isPresent());
        assertTrue(manager.begin("1.21.4", gameDirectory).isEmpty());
        assertEquals(2, manager.activeSessions().size());
    }

    @Test
    void reservedSessionCanOnlyBeClaimedOnce() {
        GameSessionManager manager = new GameSessionManager();
        GameSessionManager.Session session = manager.begin("1.21.4", gameDirectory).orElseThrow();

        assertEquals(GameSessionManager.State.LAUNCHING,
                manager.claim(session.sessionId(), "1.21.4", gameDirectory).orElseThrow().state());
        assertTrue(manager.claim(session.sessionId(), "1.21.4", gameDirectory).isEmpty());
        assertTrue(manager.markRunning(session.sessionId()));
        assertEquals(GameSessionManager.State.RUNNING,
                manager.active(session.sessionId()).orElseThrow().state());
    }

    @Test
    void staleSessionEventCannotFinishOrOverrideReplacement() {
        GameSessionManager manager = new GameSessionManager();
        GameSessionManager.Session old = manager.begin("1.21.4", gameDirectory).orElseThrow();
        manager.claim(old.sessionId(), "1.21.4", gameDirectory);
        assertTrue(manager.markRunning(old.sessionId()));
        assertEquals(GameSessionManager.State.EXITED, manager.exit(old.sessionId()).orElseThrow().state());

        GameSessionManager.Session replacement = manager.begin("1.21.4", gameDirectory).orElseThrow();

        assertFalse(manager.markRunning(old.sessionId()));
        assertTrue(manager.fail(old.sessionId()).isEmpty());
        assertEquals(replacement.sessionId(),
                manager.current("1.21.4", gameDirectory).orElseThrow().sessionId());
        assertEquals(replacement.sessionId(),
                manager.latest("1.21.4", gameDirectory).orElseThrow().sessionId());
        assertTrue(manager.session(old.sessionId()).isEmpty());
        assertTrue(manager.exit(old.sessionId()).isEmpty());
    }

    @Test
    void retainsTerminalProjectionButNotActiveSession() {
        GameSessionManager manager = new GameSessionManager();
        GameSessionManager.Session session = manager.begin("1.21.4", gameDirectory).orElseThrow();

        assertEquals(GameSessionManager.State.FAILED, manager.fail(session.sessionId()).orElseThrow().state());
        assertTrue(manager.active(session.sessionId()).isEmpty());
        assertTrue(manager.current("1.21.4", gameDirectory).isEmpty());
        assertEquals(GameSessionManager.State.FAILED,
                manager.session(session.sessionId()).orElseThrow().state());
        assertTrue(manager.begin("1.21.4", gameDirectory).isPresent());
    }

    @Test
    void cancellationCannotBeOverwrittenByLateLaunchCallbacks() {
        GameSessionManager manager = new GameSessionManager();
        GameSessionManager.Session session = manager.begin("1.21.4", gameDirectory).orElseThrow();
        manager.claim(session.sessionId(), "1.21.4", gameDirectory);

        assertEquals(GameSessionManager.State.CANCELLED,
                manager.cancel(session.sessionId()).orElseThrow().state());
        assertTrue(manager.failLaunch(session.sessionId()).isEmpty());
        assertTrue(manager.exit(session.sessionId()).isEmpty());
        assertTrue(manager.active(session.sessionId()).isEmpty());
        assertEquals(GameSessionManager.State.CANCELLED,
                manager.latest("1.21.4", gameDirectory).orElseThrow().state());
        assertTrue(manager.begin("1.21.4", gameDirectory).isPresent());
    }

    @Test
    void concurrentClaimsHaveSingleWinner() throws Exception {
        GameSessionManager manager = new GameSessionManager();
        int contenders = 8;
        ExecutorService executor = Executors.newFixedThreadPool(contenders);
        CountDownLatch ready = new CountDownLatch(contenders);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Callable<Optional<GameSessionManager.Session>>> claims = new ArrayList<>();
            for (int index = 0; index < contenders; index++) {
                String sessionId = "session-" + index;
                claims.add(() -> {
                    ready.countDown();
                    start.await();
                    return manager.claim(sessionId, "1.21.4", gameDirectory);
                });
            }
            List<Future<Optional<GameSessionManager.Session>>> results = new ArrayList<>();
            for (Callable<Optional<GameSessionManager.Session>> claim : claims) {
                results.add(executor.submit(claim));
            }
            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
            start.countDown();
            int winners = 0;
            for (Future<Optional<GameSessionManager.Session>> result : results) {
                if (result.get().isPresent()) {
                    winners++;
                }
            }
            assertEquals(1, winners);
            assertEquals(1, manager.activeSessions().size());
        } finally {
            executor.shutdownNow();
        }
    }
}
