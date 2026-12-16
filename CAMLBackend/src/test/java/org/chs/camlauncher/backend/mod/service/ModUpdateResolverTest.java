package org.chs.camlauncher.backend.mod.service;

import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModLoader;
import org.chs.camlauncher.backend.mod.model.ModProjectDetail;
import org.chs.camlauncher.backend.mod.model.ModProjectSummary;
import org.chs.camlauncher.backend.mod.model.ModSearchPage;
import org.chs.camlauncher.backend.mod.model.ModSearchQuery;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.mod.source.ModSourceClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ModUpdateResolverTest {
    @TempDir
    Path directory;

    @Test
    void fallsBackToCurseForgeOnlyForUnresolvedFiles() throws Exception {
        Path first = Files.writeString(directory.resolve("first.jar"), "first");
        Path second = Files.writeString(directory.resolve("second.jar"), "second");
        ModFile firstLatest = modFile("first.jar");
        ModFile secondLatest = modFile("second.jar");
        RecordingClient modrinth = new RecordingClient(
                ModSource.MODRINTH, true, Map.of(first, firstLatest), false);
        RecordingClient curseForge = new RecordingClient(
                ModSource.CURSEFORGE, true, Map.of(second, secondLatest), false);
        ModUpdateResolver resolver = new ModUpdateResolver(modrinth, curseForge);

        Map<Path, ModFile> resolved = resolver.resolve(
                List.of(first, second), "1.20.1", ModLoader.FABRIC);

        assertEquals(firstLatest, resolved.get(first));
        assertEquals(secondLatest, resolved.get(second));
        assertEquals(List.of(first, second), modrinth.lastFiles);
        assertEquals(List.of(second), curseForge.lastFiles,
                "已被 Modrinth 命中的文件不应再次查询 CurseForge");
    }

    @Test
    void toleratesCurseForgeFailure() throws Exception {
        Path first = Files.writeString(directory.resolve("first.jar"), "first");
        ModFile latest = modFile("first.jar");
        RecordingClient modrinth = new RecordingClient(
                ModSource.MODRINTH, true, Map.of(first, latest), false);
        RecordingClient curseForge = new RecordingClient(
                ModSource.CURSEFORGE, true, Map.of(), true);
        ModUpdateResolver resolver = new ModUpdateResolver(modrinth, curseForge);

        Map<Path, ModFile> resolved = resolver.resolve(
                List.of(first), "1.20.1", ModLoader.FABRIC);

        assertEquals(latest, resolved.get(first));
    }

    @Test
    void propagatesModrinthFailure() throws Exception {
        Path first = Files.writeString(directory.resolve("first.jar"), "first");
        RecordingClient modrinth = new RecordingClient(
                ModSource.MODRINTH, true, Map.of(), true);
        ModUpdateResolver resolver = new ModUpdateResolver(
                modrinth, new RecordingClient(ModSource.CURSEFORGE, true, Map.of(), false));

        assertThrows(IOException.class, () -> resolver.resolve(
                List.of(first), "1.20.1", ModLoader.FABRIC));
    }

    private static ModFile modFile(String fileName) {
        return new ModFile(ModSource.MODRINTH, "project", "version", "Name", "1.0",
                fileName, List.of(), "sha1", null, 1, List.of(), List.of(), List.of(), "", 0);
    }

    private static final class RecordingClient implements ModSourceClient {
        private final ModSource source;
        private final boolean available;
        private final Map<Path, ModFile> resolved;
        private final boolean fail;
        private List<Path> lastFiles = List.of();

        private RecordingClient(ModSource source, boolean available,
                                Map<Path, ModFile> resolved, boolean fail) {
            this.source = source;
            this.available = available;
            this.resolved = resolved;
            this.fail = fail;
        }

        @Override
        public ModSource source() {
            return source;
        }

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public ModSearchPage search(ModSearchQuery query, int offset, int limit) {
            return new ModSearchPage(List.of(), query.pageIndex(), limit, 0, false);
        }

        @Override
        public ModProjectDetail project(String projectId) {
            return new ModProjectDetail(new ModProjectSummary(
                    source, projectId, projectId, "", "", "", "", 0, "",
                    List.of(), List.of(), List.of(), ""), "", List.of());
        }

        @Override
        public Map<Path, ModFile> resolveUpdates(List<Path> files, String gameVersion,
                                                 ModLoader loader) throws IOException {
            lastFiles = List.copyOf(files);
            if (fail) {
                throw new IOException("failed");
            }
            return resolved;
        }
    }
}
