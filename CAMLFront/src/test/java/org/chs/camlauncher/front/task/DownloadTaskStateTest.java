package org.chs.camlauncher.front.task;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class DownloadTaskStateTest {
    private static final Map<DownloadTaskState, QueryExpectation> EXPECTED_QUERIES = Map.of(
            DownloadTaskState.QUEUED,
            new QueryExpectation(true, false, false, true),
            DownloadTaskState.RUNNING,
            new QueryExpectation(true, true, false, true),
            DownloadTaskState.CANCELLING,
            new QueryExpectation(true, false, false, false),
            DownloadTaskState.SUCCEEDED,
            new QueryExpectation(false, false, true, false),
            DownloadTaskState.FAILED,
            new QueryExpectation(false, false, true, false),
            DownloadTaskState.CANCELLED,
            new QueryExpectation(false, false, true, false)
    );

    private static final Set<Transition> EXPECTED_ALLOWED = Set.of(
            new Transition(DownloadTaskState.QUEUED, DownloadTaskState.RUNNING),
            new Transition(DownloadTaskState.QUEUED, DownloadTaskState.CANCELLED),
            new Transition(DownloadTaskState.QUEUED, DownloadTaskState.FAILED),
            new Transition(DownloadTaskState.RUNNING, DownloadTaskState.SUCCEEDED),
            new Transition(DownloadTaskState.RUNNING, DownloadTaskState.FAILED),
            new Transition(DownloadTaskState.RUNNING, DownloadTaskState.CANCELLING),
            new Transition(DownloadTaskState.RUNNING, DownloadTaskState.CANCELLED),
            new Transition(DownloadTaskState.CANCELLING, DownloadTaskState.CANCELLED),
            new Transition(DownloadTaskState.CANCELLING, DownloadTaskState.SUCCEEDED),
            new Transition(DownloadTaskState.CANCELLING, DownloadTaskState.FAILED)
    );

    @Test
    void exposesExactlySixStates() {
        assertEquals(EnumSet.allOf(DownloadTaskState.class),
                EnumSet.copyOf(EXPECTED_QUERIES.keySet()));
        assertEquals(6, DownloadTaskState.values().length);
    }

    @Test
    void stateQueriesMatchContract() {
        for (Map.Entry<DownloadTaskState, QueryExpectation> entry : EXPECTED_QUERIES.entrySet()) {
            DownloadTaskState state = entry.getKey();
            QueryExpectation expected = entry.getValue();
            assertEquals(expected.active(), state.isActive(), state + ".isActive()");
            assertEquals(expected.running(), state.isRunning(), state + ".isRunning()");
            assertEquals(expected.terminal(), state.isTerminal(), state + ".isTerminal()");
            assertEquals(expected.canCancel(), state.canCancel(), state + ".canCancel()");
        }
    }

    @Test
    void transitionMatrixMatchesContract() {
        int allowed = 0;
        int forbidden = 0;
        for (DownloadTaskState from : DownloadTaskState.values()) {
            for (DownloadTaskState to : DownloadTaskState.values()) {
                boolean expected = EXPECTED_ALLOWED.contains(new Transition(from, to));
                assertEquals(expected, DownloadTaskTransitions.allows(from, to),
                        from + " -> " + to);
                if (expected) {
                    allowed++;
                } else {
                    forbidden++;
                }
            }
        }
        assertEquals(10, EXPECTED_ALLOWED.size());
        assertEquals(36, allowed + forbidden);
        assertEquals(10, allowed);
        assertEquals(26, forbidden);
    }

    @Test
    void nullStatesAreRejected() {
        assertFalse(DownloadTaskTransitions.allows(null, DownloadTaskState.QUEUED));
        assertFalse(DownloadTaskTransitions.allows(DownloadTaskState.QUEUED, null));
        assertFalse(DownloadTaskTransitions.allows(null, null));
    }

    private record QueryExpectation(
            boolean active,
            boolean running,
            boolean terminal,
            boolean canCancel) {
    }

    private record Transition(DownloadTaskState from, DownloadTaskState to) {
    }
}
