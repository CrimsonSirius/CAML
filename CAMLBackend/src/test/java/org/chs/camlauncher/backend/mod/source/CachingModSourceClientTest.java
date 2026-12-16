package org.chs.camlauncher.backend.mod.source;

import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModLoader;
import org.chs.camlauncher.backend.mod.model.ModProjectDetail;
import org.chs.camlauncher.backend.mod.model.ModProjectSummary;
import org.chs.camlauncher.backend.mod.model.ModSearchPage;
import org.chs.camlauncher.backend.mod.model.ModSearchQuery;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class CachingModSourceClientTest {
    @Test
    void cachesProjectByIdSlugAndCaseWithinTtl() throws Exception {
        StubClient delegate = new StubClient();
        CachingModSourceClient client = new CachingModSourceClient(
                delegate, Duration.ofMinutes(5), 8);

        ModProjectDetail first = client.project("slug-1");
        ModProjectDetail second = client.project("id-1");
        ModProjectDetail third = client.project(" SLUG-1 ");

        assertEquals(1, delegate.projectCalls);
        assertSame(first, second);
        assertSame(first, third);
    }

    @Test
    void zeroTtlDisablesProjectCache() throws Exception {
        StubClient delegate = new StubClient();
        CachingModSourceClient client = new CachingModSourceClient(delegate, Duration.ZERO, 8);

        client.project("slug-1");
        client.project("slug-1");

        assertEquals(2, delegate.projectCalls);
    }

    private static final class StubClient implements ModSourceClient {
        private int projectCalls;

        @Override
        public ModSource source() {
            return ModSource.MODRINTH;
        }

        @Override
        public ModSearchPage search(ModSearchQuery query, int offset, int limit) {
            return new ModSearchPage(List.of(), query.pageIndex(), limit, 0, false);
        }

        @Override
        public ModProjectDetail project(String projectId) {
            projectCalls++;
            ModProjectSummary summary = new ModProjectSummary(
                    ModSource.MODRINTH, "id-1", "slug-1", "Name", "", "", "",
                    0, "", List.of(), List.of(), List.of(), "");
            return new ModProjectDetail(summary, "", List.of());
        }

        @Override
        public Map<Path, ModFile> resolveUpdates(List<Path> files, String gameVersion,
                                                 ModLoader loader) {
            return Map.of();
        }
    }
}
