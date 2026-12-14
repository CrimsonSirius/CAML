package org.chs.camlauncher.front.task;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GenerationGuardTest {
    @Test
    void onlyLatestTokenIsCurrent() {
        GenerationGuard guard = new GenerationGuard();
        long first = guard.next();
        long second = guard.next();

        assertTrue(!guard.isCurrent(first));
        assertTrue(guard.isCurrent(second));
    }

    @Test
    void invalidateMakesCurrentTokenStale() {
        GenerationGuard guard = new GenerationGuard();
        long token = guard.next();

        guard.invalidate();

        assertTrue(!guard.isCurrent(token));
    }

    @Test
    void acceptDropsStaleCallbacks() {
        GenerationGuard guard = new GenerationGuard();
        List<String> values = new ArrayList<>();
        long first = guard.next();
        long second = guard.next();

        guard.accept(first, (String value) -> values.add("first:" + value)).accept("a");
        guard.accept(second, (String value) -> values.add("second:" + value)).accept("b");

        assertEquals(List.of("second:b"), values);
    }

    @Test
    void acceptRunnableDropsStaleCallbacks() {
        GenerationGuard guard = new GenerationGuard();
        List<String> events = new ArrayList<>();
        long first = guard.next();
        long second = guard.next();

        guard.accept(first, () -> events.add("first")).run();
        guard.accept(second, () -> events.add("second")).run();

        assertEquals(List.of("second"), events);
    }
}
