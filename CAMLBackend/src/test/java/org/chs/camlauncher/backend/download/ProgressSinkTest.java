package org.chs.camlauncher.backend.download;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProgressSinkTest {
    @Test
    void keepsProgressMonotonicAndFinishesAtFinalValue() {
        List<DownloadListener.DownloadProgress> events = new ArrayList<>();
        ProgressSink sink = new ProgressSink(events::add, "item");

        sink.report(500, 1000);
        sink.report(100, 1000);
        sink.report(1000, 1000);
        sink.finish(1000, 1000);

        assertEquals(
                List.of(
                        new DownloadListener.DownloadProgress("item", 500, 1000),
                        new DownloadListener.DownloadProgress("item", 1000, 1000)
                ),
                events
        );
    }

    @Test
    void normalizesNegativeValuesAndEmitsCompletion() {
        List<DownloadListener.DownloadProgress> events = new ArrayList<>();
        ProgressSink sink = new ProgressSink(events::add, "legacy");

        sink.report(-1, -1);
        sink.finish(42, -1);

        assertEquals(0, events.getFirst().downloaded());
        assertEquals(0, events.getFirst().total());
        assertEquals(42, events.getLast().downloaded());
        assertEquals(0, events.getLast().total());
    }
}
