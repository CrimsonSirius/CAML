package org.chs.camlauncher.backend.download.plan;

import org.chs.camlauncher.backend.metadata.model.AssetIndexFile;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.download.model.DownloadItem;
import org.chs.camlauncher.backend.download.model.DownloadPlan;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.OfficialDownloadSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AssetDownloadPlannerTest {
    @TempDir
    Path assetsDirectory;

    @Test
    void plansAssetObjects() {
        AssetIndexFile index = new MetadataService().parseAssetIndex("""
                {
                  "objects": {
                    "minecraft/sounds/click.ogg": {
                      "hash": "0123456789abcdef0123456789abcdef01234567",
                      "size": 42
                    }
                  }
                }
                """);

        DownloadPlan plan = new AssetDownloadPlanner(
                List.of(OfficialDownloadSource.INSTANCE),
                "https://resources.download.minecraft.net/"
        ).plan(index, assetsDirectory);

        assertEquals(1, plan.items().size());
        DownloadItem item = plan.items().getFirst();
        assertTrue(item.destination().endsWith(Path.of(
                "objects", "01", "0123456789abcdef0123456789abcdef01234567")));
        assertEquals(
                "https://resources.download.minecraft.net/01/0123456789abcdef0123456789abcdef01234567",
                item.candidates().getFirst().toString()
        );
    }

    @Test
    void rejectsInvalidAssetHash() {
        AssetIndexFile index = new MetadataService().parseAssetIndex("""
                {
                  "objects": {
                    "minecraft/sounds/click.ogg": {
                      "hash": "../../outside",
                      "size": 42
                    }
                  }
                }
                """);

        AssetDownloadPlanner planner = new AssetDownloadPlanner(
                List.of(OfficialDownloadSource.INSTANCE),
                "https://resources.download.minecraft.net/"
        );

        assertThrows(IllegalArgumentException.class, () -> planner.plan(index, assetsDirectory));
    }

    @Test
    void freezesSourceSnapshotForEveryAssetItem() {
        AssetIndexFile index = new MetadataService().parseAssetIndex("""
                {
                  "objects": {
                    "minecraft/a": {
                      "hash": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                      "size": 1
                    },
                    "minecraft/b": {
                      "hash": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                      "size": 2
                    }
                  }
                }
                """);

        CountingSource sourceB = new CountingSource("B", "https://b.example/", null);
        AtomicReference<DownloadSourceProvider> providerRef = new AtomicReference<>();
        CountingSource sourceA = new CountingSource(
                "A",
                "https://a.example/",
                () -> providerRef.get().replaceSources(List.of(sourceB))
        );
        DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(sourceA));
        providerRef.set(provider);

        AssetDownloadPlanner planner = new AssetDownloadPlanner(
                provider, "https://resources.download.minecraft.net/");

        DownloadPlan first = planner.plan(index, assetsDirectory);

        assertEquals(2, first.items().size());
        assertTrue(first.items().stream().allMatch(item ->
                "a.example".equals(item.candidates().getFirst().getHost())));
        assertEquals(2, sourceA.calls());
        assertEquals(0, sourceB.calls());

        DownloadPlan second = planner.plan(index, assetsDirectory);

        assertEquals(2, second.items().size());
        assertTrue(second.items().stream().allMatch(item ->
                "b.example".equals(item.candidates().getFirst().getHost())));
        assertEquals(2, sourceB.calls());
    }

    @Test
    void deduplicatesObjectsByDestinationAndKeepsSize() {
        AssetIndexFile index = new MetadataService().parseAssetIndex("""
                {
                  "objects": {
                    "minecraft/a-copy-one": {
                      "hash": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                      "size": 7
                    },
                    "minecraft/a-copy-two": {
                      "hash": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                      "size": 7
                    }
                  }
                }
                """);

        DownloadPlan plan = new AssetDownloadPlanner(
                List.of(OfficialDownloadSource.INSTANCE),
                "https://resources.download.minecraft.net/"
        ).plan(index, assetsDirectory);

        assertEquals(1, plan.items().size());
        assertEquals(7L, plan.items().getFirst().size());
    }

    private static final class CountingSource implements DownloadSource {
        private final String name;
        private final String prefix;
        private final Runnable onFirstCall;
        private final AtomicInteger calls = new AtomicInteger();

        private CountingSource(String name, String prefix, Runnable onFirstCall) {
            this.name = name;
            this.prefix = prefix;
            this.onFirstCall = onFirstCall;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public List<URI> candidates(URI original) {
            if (calls.incrementAndGet() == 1 && onFirstCall != null) {
                onFirstCall.run();
            }
            return List.of(URI.create(prefix + original.getHost() + original.getRawPath()));
        }

        private int calls() {
            return calls.get();
        }
    }
}
