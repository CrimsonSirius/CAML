package org.chs.camlauncher.front.controller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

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
    }

    @Test
    void staleSessionEventCannotFinishOrOverrideNewSession() {
        GameSessionManager manager = new GameSessionManager();
        GameSessionManager.Session old = manager.begin("1.21.4", gameDirectory).orElseThrow();
        assertTrue(manager.markRunning(old.sessionId()));
        assertEquals(GameSessionManager.State.RUNNING,
                manager.active(old.sessionId()).orElseThrow().state());

        assertTrue(manager.finish(old.sessionId()).isPresent());
        GameSessionManager.Session replacement = manager.begin("1.21.4", gameDirectory).orElseThrow();

        assertTrue(manager.finish(old.sessionId()).isEmpty());
        assertFalse(manager.markRunning(old.sessionId()));
        assertEquals(replacement.sessionId(),
                manager.current("1.21.4", gameDirectory).orElseThrow().sessionId());
    }
}
