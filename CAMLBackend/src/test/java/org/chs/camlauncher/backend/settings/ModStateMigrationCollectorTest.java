package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.settings.ModStateMigrationCollector.KnownInstance;
import org.chs.camlauncher.backend.settings.ModStateMigrationCollector.ObservationSnapshot;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.CandidateDirectories;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Decision;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.DiskState;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.MigrationPlan;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Outcome;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.PlanStatus;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateMigrationCollectorTest {
    @TempDir
    Path temp;

    @Test
    void t36InvalidLegacyDoesNotTouchDisk() throws IOException {
        Path game = temp.resolve("t36/game");
        KnownInstance known = new KnownInstance(game, "A");
        NoDiskObserver observer = new NoDiskObserver();
        NoDiskAttributesReader reader = new NoDiskAttributesReader();
        ModStateMigrationCollector collector =
                new ModStateMigrationCollector(observer, reader);

        ObservationSnapshot snapshot = collector.collect(
                legacyInvalid(), currentAbsent(), List.of(known));
        MigrationPlan plan = collector.plan(
                legacyInvalid(), currentAbsent(), List.of(known));

        assertTrue(snapshot.knownInstances().isEmpty());
        assertTrue(snapshot.observations().isEmpty());
        assertBlocked(plan, PlanStatus.BLOCKED_LEGACY_INVALID);
        assertEquals(0, observer.calls);
        assertEquals(0, reader.calls);
    }

    @Test
    void t37PartialLegacyDoesNotTouchDisk() throws IOException {
        Path game = temp.resolve("t37/game");
        KnownInstance known = new KnownInstance(game, "A");
        NoDiskObserver observer = new NoDiskObserver();
        NoDiskAttributesReader reader = new NoDiskAttributesReader();
        ModStateMigrationCollector collector =
                new ModStateMigrationCollector(observer, reader);
        LegacyModStateCodec.Decoded legacy = legacyPartial(
                Map.of(key(game, "A"), List.of("old.jar")));

        MigrationPlan plan = collector.plan(legacy, currentAbsent(), List.of(known));

        assertBlocked(plan, PlanStatus.BLOCKED_LEGACY_PARTIAL);
        assertEquals(0, observer.calls);
        assertEquals(0, reader.calls);
    }

    @Test
    void t38InvalidCurrentDoesNotTouchDisk() throws IOException {
        Path game = temp.resolve("t38/game");
        KnownInstance known = new KnownInstance(game, "A");
        NoDiskObserver observer = new NoDiskObserver();
        NoDiskAttributesReader reader = new NoDiskAttributesReader();
        ModStateMigrationCollector collector =
                new ModStateMigrationCollector(observer, reader);

        MigrationPlan plan = collector.plan(
                legacyStates(Map.of(key(game, "A"), List.of("old.jar"))),
                currentInvalid(),
                List.of(known)
        );

        assertBlocked(plan, PlanStatus.BLOCKED_CURRENT_INVALID);
        assertEquals(0, observer.calls);
        assertEquals(0, reader.calls);
    }

    @Test
    void t39UnsupportedCurrentDoesNotTouchDisk() throws IOException {
        Path game = temp.resolve("t39/game");
        KnownInstance known = new KnownInstance(game, "A");
        NoDiskObserver observer = new NoDiskObserver();
        NoDiskAttributesReader reader = new NoDiskAttributesReader();
        ModStateMigrationCollector collector =
                new ModStateMigrationCollector(observer, reader);

        MigrationPlan plan = collector.plan(
                legacyStates(Map.of(key(game, "A"), List.of("old.jar"))),
                currentUnsupported(),
                List.of(known)
        );

        assertBlocked(plan, PlanStatus.BLOCKED_CURRENT_UNSUPPORTED);
        assertEquals(0, observer.calls);
        assertEquals(0, reader.calls);
    }

    @Test
    void t40AbsentLegacyDoesNotTouchDisk() throws IOException {
        Path game = temp.resolve("t40/game");
        KnownInstance known = new KnownInstance(game, "A");
        NoDiskObserver observer = new NoDiskObserver();
        NoDiskAttributesReader reader = new NoDiskAttributesReader();
        ModStateMigrationCollector collector =
                new ModStateMigrationCollector(observer, reader);

        ObservationSnapshot snapshot = collector.collect(
                legacyAbsent(), currentAbsent(), List.of(known));
        MigrationPlan plan = collector.plan(
                legacyAbsent(), currentAbsent(), List.of(known));

        assertTrue(snapshot.knownInstances().isEmpty());
        assertTrue(snapshot.observations().isEmpty());
        assertEquals(PlanStatus.READY, plan.status());
        assertTrue(plan.decisions().isEmpty());
        assertEquals(0, observer.calls);
        assertEquals(0, reader.calls);
    }

    @Test
    void t41NoHistoricalFileNamesDoesNotTouchDisk() throws IOException {
        Path game = temp.resolve("t41/game");
        KnownInstance known = new KnownInstance(game, "A");
        NoDiskObserver observer = new NoDiskObserver();
        NoDiskAttributesReader reader = new NoDiskAttributesReader();
        ModStateMigrationCollector collector =
                new ModStateMigrationCollector(observer, reader);
        LegacyModStateCodec.Decoded legacy = legacyStates(
                Map.of(key(game, "A"), List.of()));

        ObservationSnapshot snapshot = collector.collect(
                legacy, currentAbsent(), List.of(known));
        MigrationPlan plan = collector.plan(legacy, currentAbsent(), List.of(known));

        assertTrue(snapshot.knownInstances().isEmpty());
        assertTrue(snapshot.observations().isEmpty());
        assertEquals(PlanStatus.READY, plan.status());
        assertTrue(plan.decisions().isEmpty());
        assertEquals(0, observer.calls);
        assertEquals(0, reader.calls);
    }

    @Test
    void t42NoKnownInstancesDoesNotTouchDisk() throws IOException {
        Path game = temp.resolve("t42/game");
        NoDiskObserver observer = new NoDiskObserver();
        NoDiskAttributesReader reader = new NoDiskAttributesReader();
        ModStateMigrationCollector collector =
                new ModStateMigrationCollector(observer, reader);
        LegacyModStateCodec.Decoded legacy = legacyStates(
                Map.of(key(game, "A"), List.of("old.jar")));

        ObservationSnapshot snapshot = collector.collect(
                legacy, currentAbsent(), List.of());
        MigrationPlan plan = collector.plan(legacy, currentAbsent(), List.of());

        assertTrue(snapshot.knownInstances().isEmpty());
        assertTrue(snapshot.observations().isEmpty());
        assertUnresolved(onlyDecision(plan), Outcome.UNRESOLVED_UNKNOWN_INSTANCE);
        assertEquals(0, observer.calls);
        assertEquals(0, reader.calls);
    }

    @Test
    void t43UnknownHistoricalKeyDoesNotTouchKnownInstancePaths() throws IOException {
        Path game = createInstance("t43", "B");
        KnownInstance known = new KnownInstance(game, "B");
        NoDiskObserver observer = new NoDiskObserver();
        NoDiskAttributesReader reader = new NoDiskAttributesReader();
        ModStateMigrationCollector collector =
                new ModStateMigrationCollector(observer, reader);
        String unknownKey = key(temp.resolve("t43/other-game"), "A");
        LegacyModStateCodec.Decoded legacy = legacyStates(
                Map.of(unknownKey, List.of("old.jar")));

        ObservationSnapshot snapshot = collector.collect(
                legacy, currentAbsent(), List.of(known));
        MigrationPlan plan = collector.plan(legacy, currentAbsent(), List.of(known));

        assertTrue(snapshot.knownInstances().isEmpty());
        assertTrue(snapshot.observations().isEmpty());
        Decision decision = onlyDecision(plan);
        assertUnresolved(decision, Outcome.UNRESOLVED_UNKNOWN_INSTANCE);
        assertEquals(unknownKey, decision.legacyInstanceKey());
        assertEquals(0, observer.calls);
        assertEquals(0, reader.calls);
    }

    @Test
    void t44NormalInstanceGeneratesSharedAndFullCandidates() throws IOException {
        Path game = createInstance("t44", "A");
        String legacyKey = key(game, "A");
        ModStateMigrationCollector collector = new ModStateMigrationCollector();

        ObservationSnapshot snapshot = collector.collect(
                legacyFor(game, "A", "old.jar"),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"))
        );

        CandidateDirectories candidates = snapshot.knownInstances().get(legacyKey);
        assertNotNull(candidates);
        assertEquals(sharedMods(game), candidates.sharedModsDirectory());
        assertEquals(isolatedMods(game, "A"), candidates.isolatedModsDirectory());
        assertEquals(2, candidates.distinctDirectories().size());
        assertEquals(DiskState.MISSING,
                snapshot.observations().get(ModStateKey.of(sharedMods(game), "old.jar")));
        assertEquals(DiskState.MISSING,
                snapshot.observations().get(
                        ModStateKey.of(isolatedMods(game, "A"), "old.jar")));
        assertFalse(Files.exists(sharedMods(game)));
        assertFalse(Files.exists(isolatedMods(game, "A")));
    }

    @Test
    void t45ModpackMarkerProducesOnlyFullCandidate() throws IOException {
        Path game = createInstance("t45", "A");
        write(game.resolve("versions/A").resolve(GameDataLayout.MODPACK_MARKER_FILE), "{}");
        String legacyKey = key(game, "A");
        ModStateMigrationCollector collector = new ModStateMigrationCollector();

        ObservationSnapshot snapshot = collector.collect(
                legacyFor(game, "A", "old.jar"),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"))
        );

        CandidateDirectories candidates = snapshot.knownInstances().get(legacyKey);
        assertNotNull(candidates);
        Path fullMods = isolatedMods(game, "A");
        assertEquals(fullMods, candidates.sharedModsDirectory());
        assertEquals(fullMods, candidates.isolatedModsDirectory());
        assertEquals(List.of(fullMods), candidates.distinctDirectories());
    }

    @Test
    void t46ModpackMarkerDirectoryStopsCollection() throws IOException {
        Path game = createInstance("t46", "A");
        Path marker = game.resolve("versions/A").resolve(GameDataLayout.MODPACK_MARKER_FILE);
        Files.createDirectory(marker);
        ModStateMigrationCollector collector = new ModStateMigrationCollector();

        IOException failure = assertThrows(IOException.class, () -> collector.collect(
                legacyFor(game, "A", "old.jar"),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"))
        ));

        assertTrue(failure.getMessage().contains("整合包标记"));
        assertTrue(Files.isDirectory(marker));
    }

    @Test
    void t47ModpackMarkerAccessDeniedStopsCollection() throws IOException {
        Path game = createInstance("t47", "A");
        Path marker = game.resolve("versions/A").resolve(GameDataLayout.MODPACK_MARKER_FILE);
        write(marker, "{}");
        NoDiskObserver observer = new NoDiskObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(
                observer,
                path -> {
                    if (path.equals(marker)) {
                        throw new AccessDeniedException(path.toString());
                    }
                    return realAttributes(path);
                }
        );

        IOException failure = assertThrows(IOException.class, () -> collector.collect(
                legacyFor(game, "A", "old.jar"),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"))
        ));

        assertTrue(failure.getMessage().contains("整合包标记"));
        assertTrue(hasCause(failure, AccessDeniedException.class));
        assertEquals(0, observer.calls);
    }

    @Test
    void t48MissingInstanceDirectoryStopsCollection() throws IOException {
        Path game = temp.resolve("t48/game");
        Files.createDirectories(game.resolve("versions"));
        NoDiskObserver observer = new NoDiskObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);

        IOException failure = assertThrows(IOException.class, () -> collector.collect(
                legacyFor(game, "A", "old.jar"),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"))
        ));

        assertTrue(failure.getMessage().contains("实例目录"));
        assertTrue(hasCause(failure, NoSuchFileException.class));
        assertEquals(0, observer.calls);
        assertFalse(Files.exists(game.resolve("versions/A")));
    }

    @Test
    void t49MissingVersionJsonStopsCollection() throws IOException {
        Path game = temp.resolve("t49/game");
        Path versionDirectory = game.resolve("versions/A");
        Files.createDirectories(versionDirectory);
        NoDiskObserver observer = new NoDiskObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);

        IOException failure = assertThrows(IOException.class, () -> collector.collect(
                legacyFor(game, "A", "old.jar"),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"))
        ));

        assertTrue(failure.getMessage().contains("实例版本 JSON"));
        assertTrue(hasCause(failure, NoSuchFileException.class));
        assertEquals(0, observer.calls);
        assertFalse(Files.exists(versionDirectory.resolve("A.json")));
    }

    @Test
    void t50MissingGameDirectoryIsNotCreated() {
        Path game = temp.resolve("t50/missing-game");
        assertFalse(Files.exists(game));
        NoDiskObserver observer = new NoDiskObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);

        IOException failure = assertThrows(IOException.class, () -> collector.collect(
                legacyFor(game, "A", "old.jar"),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"))
        ));

        assertTrue(hasCause(failure, NoSuchFileException.class));
        assertEquals(0, observer.calls);
        assertFalse(Files.exists(game));
    }

    @Test
    void t51InvalidInstanceIdIsRejected() {
        Path game = temp.resolve("t51/game");
        List<String> invalidIds = List.of(
                "",
                "   ",
                " A",
                "A ",
                "A.",
                ".",
                "..",
                "A/B",
                "A\\B",
                "A:B",
                "A*B",
                "A?B",
                "A\"B",
                "A<B",
                "A>B",
                "A|B",
                "A\0B",
                "A\nB",
                "A\tB"
        );

        for (String instanceId : invalidIds) {
            assertThrows(IllegalArgumentException.class,
                    () -> new KnownInstance(game, instanceId), instanceId);
        }
        assertThrows(NullPointerException.class, () -> new KnownInstance(game, null));
    }

    @Test
    void t52RelativeGameDirectoryIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new KnownInstance(Path.of("relative/game"), "A"));
        assertThrows(IllegalArgumentException.class,
                () -> new KnownInstance(Path.of("game/../game"), "A"));
        assertThrows(NullPointerException.class,
                () -> new KnownInstance(null, "A"));
    }

    @Test
    void t53DuplicateKnownInstanceIsObservedOnce() throws IOException {
        Path game = createInstance("t53", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        KnownInstance first = new KnownInstance(game, "A");
        KnownInstance duplicate = new KnownInstance(game.resolve("."), "A");
        assertEquals(first, duplicate);
        RecordingObserver observer = new RecordingObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);
        String legacyKey = key(game, "A");

        ObservationSnapshot snapshot = collector.collect(
                legacyStates(Map.of(legacyKey, List.of("old.jar"))),
                currentAbsent(),
                List.of(first, duplicate)
        );

        assertEquals(1, snapshot.knownInstances().size());
        assertEquals(1, observer.callCount(sharedMods(game)));
        assertEquals(1, observer.callCount(isolatedMods(game, "A")));
    }

    @Test
    void t54TwoNoneInstancesShareRootDirectoryAndObserveOnce() throws IOException {
        Path game = createInstance("t54", "A");
        addInstance(game, "B");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        String keyA = key(game, "A");
        String keyB = key(game, "B");
        RecordingObserver observer = new RecordingObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);

        collector.collect(
                legacyStates(Map.of(
                        keyA, List.of("old.jar"),
                        keyB, List.of("old.jar"))),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"), new KnownInstance(game, "B"))
        );

        assertEquals(1, observer.callCount(sharedMods(game)));
        assertEquals(1, observer.callCount(isolatedMods(game, "A")));
        assertEquals(1, observer.callCount(isolatedMods(game, "B")));
    }

    @Test
    void t55TwoFullDirectoriesAreObservedSeparately() throws IOException {
        Path game = createInstance("t55", "A");
        addInstance(game, "B");
        write(isolatedMods(game, "A").resolve("a.jar"), "a");
        write(isolatedMods(game, "B").resolve("b.jar"), "b");
        String keyA = key(game, "A");
        String keyB = key(game, "B");
        RecordingObserver observer = new RecordingObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);

        MigrationPlan plan = collector.plan(
                legacyStates(Map.of(
                        keyA, List.of("a.jar"),
                        keyB, List.of("b.jar"))),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"), new KnownInstance(game, "B"))
        );

        assertEquals(1, observer.callCount(isolatedMods(game, "A")));
        assertEquals(1, observer.callCount(isolatedMods(game, "B")));
        assertCandidate(
                decisionFor(plan, keyA, "a.jar"),
                Outcome.CANDIDATE_ENABLED_FILE,
                isolatedMods(game, "A"),
                "a.jar");
        assertCandidate(
                decisionFor(plan, keyB, "b.jar"),
                Outcome.CANDIDATE_ENABLED_FILE,
                isolatedMods(game, "B"),
                "b.jar");
    }

    @Test
    void t56SharedDirectoryMergesHistoricalFileNames() throws IOException {
        Path game = createInstance("t56", "A");
        addInstance(game, "B");
        String keyA = key(game, "A");
        String keyB = key(game, "B");
        RecordingObserver observer = new RecordingObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);

        collector.collect(
                legacyStates(Map.of(
                        keyA, List.of("a.jar", "shared.jar"),
                        keyB, List.of("b.jar", "shared.jar"))),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"), new KnownInstance(game, "B"))
        );

        assertEquals(Set.of("a.jar", "b.jar", "shared.jar"),
                observer.requestedNames.get(sharedMods(game)));
        assertEquals(Set.of("a.jar", "shared.jar"),
                observer.requestedNames.get(isolatedMods(game, "A")));
        assertEquals(Set.of("b.jar", "shared.jar"),
                observer.requestedNames.get(isolatedMods(game, "B")));
        assertEquals(1, observer.callCount(sharedMods(game)));
    }

    @Test
    void t57DuplicateHistoricalFileNameIsObservedOnce() throws IOException {
        Path game = createInstance("t57", "A");
        addInstance(game, "B");
        String keyA = key(game, "A");
        String keyB = key(game, "B");
        RecordingObserver observer = new RecordingObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);

        collector.collect(
                legacyStates(Map.of(
                        keyA, List.of("old.jar", "old.jar"),
                        keyB, List.of("old.jar"))),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"), new KnownInstance(game, "B"))
        );

        assertEquals(Set.of("old.jar"), observer.requestedNames.get(sharedMods(game)));
        assertEquals(1, observer.requestedNames.get(sharedMods(game)).size());
        assertEquals(1, observer.requestedNames.get(isolatedMods(game, "A")).size());
        assertEquals(1, observer.requestedNames.get(isolatedMods(game, "B")).size());
    }

    @Test
    void t58InvalidHistoricalFileNameKeepsInstanceButSkipsObserver() throws IOException {
        Path game = createInstance("t58", "A");
        String legacyKey = key(game, "A");
        RecordingObserver observer = new RecordingObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);
        LegacyModStateCodec.Decoded legacy = legacyStates(
                Map.of(legacyKey, List.of("old.jar.disabled")));

        ObservationSnapshot snapshot = collector.collect(
                legacy, currentAbsent(), List.of(new KnownInstance(game, "A")));
        MigrationPlan plan = collector.plan(
                legacy, currentAbsent(), List.of(new KnownInstance(game, "A")));

        assertEquals(Set.of(legacyKey), snapshot.knownInstances().keySet());
        assertTrue(snapshot.observations().isEmpty());
        assertTrue(observer.callCounts.isEmpty());
        Decision decision = onlyDecision(plan);
        assertUnresolved(decision, Outcome.UNRESOLVED_INVALID_NAME);
        assertEquals("old.jar.disabled", decision.legacyFileName());
    }

    @Test
    void t59ValidAndInvalidHistoricalFileNamesCoexist() throws IOException {
        Path game = createInstance("t59", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        String legacyKey = key(game, "A");
        RecordingObserver observer = new RecordingObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);

        MigrationPlan plan = collector.plan(
                legacyStates(Map.of(
                        legacyKey,
                        List.of("old.jar", "bad.txt", "../evil.jar", "old.jar.disabled"))),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"))
        );

        assertEquals(Set.of("old.jar"), observer.requestedNames.get(sharedMods(game)));
        assertEquals(4, plan.decisions().size());
        assertCandidate(
                decisionFor(plan, legacyKey, "old.jar"),
                Outcome.CANDIDATE_ENABLED_FILE,
                sharedMods(game),
                "old.jar");
        assertUnresolved(
                decisionFor(plan, legacyKey, "bad.txt"),
                Outcome.UNRESOLVED_INVALID_NAME);
        assertUnresolved(
                decisionFor(plan, legacyKey, "../evil.jar"),
                Outcome.UNRESOLVED_INVALID_NAME);
        assertUnresolved(
                decisionFor(plan, legacyKey, "old.jar.disabled"),
                Outcome.UNRESOLVED_INVALID_NAME);
    }

    @Test
    void t60OnlyInstancesWithHistoricalRecordsAreObserved() throws IOException {
        Path game = createInstance("t60", "A");
        addInstance(game, "B");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        String keyA = key(game, "A");
        RecordingObserver observer = new RecordingObserver();
        CountingAttributesReader reader = new CountingAttributesReader();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer, reader);

        ObservationSnapshot snapshot = collector.collect(
                legacyStates(Map.of(keyA, List.of("old.jar"))),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"), new KnownInstance(game, "B"))
        );

        assertEquals(Set.of(keyA), snapshot.knownInstances().keySet());
        Path versionB = game.resolve("versions/B");
        assertTrue(observer.callCounts.keySet().stream()
                .noneMatch(path -> path.startsWith(versionB)));
        assertTrue(reader.readPaths.stream()
                .noneMatch(path -> path.startsWith(versionB)));
    }

    @Test
    void t61SharedEnabledFileProducesEnabledCandidate() throws IOException {
        Path game = createInstance("t61", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");

        MigrationPlan plan = planSingle(game, "A", "old.jar");

        assertCandidate(
                onlyDecision(plan),
                Outcome.CANDIDATE_ENABLED_FILE,
                sharedMods(game),
                "old.jar");
    }

    @Test
    void t62IsolatedDisabledFileProducesDisabledCandidate() throws IOException {
        Path game = createInstance("t62", "A");
        write(isolatedMods(game, "A").resolve("old.jar.disabled"), "disabled");

        MigrationPlan plan = planSingle(game, "A", "old.jar");

        assertCandidate(
                onlyDecision(plan),
                Outcome.CANDIDATE_DISABLED_FILE,
                isolatedMods(game, "A"),
                "old.jar");
    }

    @Test
    void t63BothDirectoriesPresentAreAmbiguous() throws IOException {
        Path game = createInstance("t63", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        write(isolatedMods(game, "A").resolve("old.jar"), "enabled");

        assertUnresolved(
                onlyDecision(planSingle(game, "A", "old.jar")),
                Outcome.UNRESOLVED_AMBIGUOUS);
    }

    @Test
    void t64BothDirectoriesMissingAreUnresolvedMissing() throws IOException {
        Path game = createInstance("t64", "A");

        assertUnresolved(
                onlyDecision(planSingle(game, "A", "old.jar")),
                Outcome.UNRESOLVED_MISSING);
    }

    @Test
    void t65UnreadableCandidateIsUnresolvedUnavailable() throws IOException {
        Path game = createInstance("t65", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        Files.writeString(isolatedMods(game, "A"), "not-a-directory",
                StandardCharsets.UTF_8);

        assertUnresolved(
                onlyDecision(planSingle(game, "A", "old.jar")),
                Outcome.UNRESOLVED_UNAVAILABLE);
    }

    @Test
    void t66CoexistingFileVariantsAreConflict() throws IOException {
        Path game = createInstance("t66", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        write(sharedMods(game).resolve("old.jar.disabled"), "disabled");

        assertUnresolved(
                onlyDecision(planSingle(game, "A", "old.jar")),
                Outcome.UNRESOLVED_CONFLICT);
    }

    @Test
    void t67ExplicitEnabledStateIsKept() throws IOException {
        Path game = createInstance("t67", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        ModStateKey target = ModStateKey.of(sharedMods(game), "old.jar");

        MigrationPlan plan = collector().plan(
                legacyFor(game, "A", "old.jar"),
                currentValid(ModStateSnapshot.empty()
                        .with(target, ModEnabledState.ENABLED)),
                List.of(new KnownInstance(game, "A"))
        );

        assertKeepExplicit(onlyDecision(plan), Outcome.KEEP_EXPLICIT_ENABLED, target);
    }

    @Test
    void t68ExplicitDisabledStateIsKept() throws IOException {
        Path game = createInstance("t68", "A");
        write(isolatedMods(game, "A").resolve("old.jar.disabled"), "disabled");
        ModStateKey target = ModStateKey.of(isolatedMods(game, "A"), "old.jar");

        MigrationPlan plan = collector().plan(
                legacyFor(game, "A", "old.jar"),
                currentValid(ModStateSnapshot.empty()
                        .with(target, ModEnabledState.DISABLED)),
                List.of(new KnownInstance(game, "A"))
        );

        assertKeepExplicit(onlyDecision(plan), Outcome.KEEP_EXPLICIT_DISABLED, target);
    }

    @Test
    void t69SharedUniqueCandidateProducesTwoDecisionsForSameTarget() throws IOException {
        Path game = createInstance("t69", "A");
        addInstance(game, "B");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        String keyA = key(game, "A");
        String keyB = key(game, "B");

        MigrationPlan plan = collector().plan(
                legacyStates(Map.of(
                        keyA, List.of("old.jar"),
                        keyB, List.of("old.jar"))),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"), new KnownInstance(game, "B"))
        );

        assertEquals(2, plan.decisions().size());
        Decision first = decisionFor(plan, keyA, "old.jar");
        Decision second = decisionFor(plan, keyB, "old.jar");
        assertCandidate(first, Outcome.CANDIDATE_ENABLED_FILE, sharedMods(game), "old.jar");
        assertCandidate(second, Outcome.CANDIDATE_ENABLED_FILE, sharedMods(game), "old.jar");
        assertNotEquals(first.legacyInstanceKey(), second.legacyInstanceKey());
        assertEquals(first.target(), second.target());
        assertEquals(Optional.of(ModStateKey.of(sharedMods(game), "old.jar")), first.target());
    }

    @Test
    void t70ModpackForcesFullAndIgnoresRootFile() throws IOException {
        Path game = createInstance("t70", "A");
        write(game.resolve("versions/A").resolve(GameDataLayout.MODPACK_MARKER_FILE), "{}");
        write(sharedMods(game).resolve("old.jar"), "root-enabled");
        write(isolatedMods(game, "A").resolve("old.jar.disabled"), "isolated-disabled");

        MigrationPlan plan = planSingle(game, "A", "old.jar");

        assertCandidate(
                onlyDecision(plan),
                Outcome.CANDIDATE_DISABLED_FILE,
                isolatedMods(game, "A"),
                "old.jar");
    }

    @Test
    void t71ObservationSnapshotMapsAreImmutableAndDefensive() {
        Path mods = temp.resolve("t71/mods");
        CandidateDirectories candidates = new CandidateDirectories(mods, mods);
        ModStateKey key = ModStateKey.of(mods, "old.jar");
        Map<String, CandidateDirectories> known = new LinkedHashMap<>();
        known.put("legacy-key", candidates);
        Map<ModStateKey, DiskState> observations = new LinkedHashMap<>();
        observations.put(key, DiskState.ENABLED_FILE);

        ObservationSnapshot snapshot = new ObservationSnapshot(known, observations);
        known.clear();
        observations.clear();

        assertEquals(1, snapshot.knownInstances().size());
        assertEquals(1, snapshot.observations().size());
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.knownInstances().put("other", candidates));
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.observations().put(key, DiskState.MISSING));
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.knownInstances().clear());
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.observations().clear());
        assertThrows(NullPointerException.class,
                () -> new ObservationSnapshot(null, Map.of()));
        assertThrows(NullPointerException.class,
                () -> new ObservationSnapshot(Map.of(), null));

        Map<String, CandidateDirectories> nullKey = new LinkedHashMap<>();
        nullKey.put(null, candidates);
        assertThrows(NullPointerException.class,
                () -> new ObservationSnapshot(nullKey, Map.of()));
        Map<ModStateKey, DiskState> nullValue = new LinkedHashMap<>();
        nullValue.put(key, null);
        assertThrows(NullPointerException.class,
                () -> new ObservationSnapshot(Map.of(), nullValue));
    }

    @Test
    void t72MutatingInputListDoesNotChangeSnapshot() throws IOException {
        Path game = createInstance("t72", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        String legacyKey = key(game, "A");
        List<KnownInstance> instances = new ArrayList<>();
        instances.add(new KnownInstance(game, "A"));
        ModStateMigrationCollector collector = new ModStateMigrationCollector();

        ObservationSnapshot snapshot = collector.collect(
                legacyStates(Map.of(legacyKey, List.of("old.jar"))),
                currentAbsent(),
                instances
        );
        instances.clear();

        assertEquals(1, snapshot.knownInstances().size());
        assertEquals(DiskState.ENABLED_FILE,
                snapshot.observations().get(ModStateKey.of(sharedMods(game), "old.jar")));
    }

    @Test
    void t73DiskChangesAfterCollectAreVisibleOnlyToNewCollect() throws IOException {
        Path game = createInstance("t73", "A");
        Path sharedFile = sharedMods(game).resolve("old.jar");
        write(sharedFile, "enabled");
        String legacyKey = key(game, "A");
        LegacyModStateCodec.Decoded legacy = legacyStates(
                Map.of(legacyKey, List.of("old.jar")));
        ModStateMigrationCollector collector = new ModStateMigrationCollector();
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));
        ModStateKey sharedKey = ModStateKey.of(sharedMods(game), "old.jar");

        ObservationSnapshot first = collector.collect(legacy, currentAbsent(), instances);
        Files.delete(sharedFile);
        write(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        ObservationSnapshot second = collector.collect(legacy, currentAbsent(), instances);

        assertEquals(DiskState.ENABLED_FILE, first.observations().get(sharedKey));
        assertEquals(DiskState.DISABLED_FILE, second.observations().get(sharedKey));
        assertNotEquals(first, second);
    }

    @Test
    void t74RepeatedCollectWithSameInputIsEqual() throws IOException {
        Path game = createInstance("t74", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        write(isolatedMods(game, "A").resolve("old.jar.disabled"), "disabled");
        LegacyModStateCodec.Decoded legacy = legacyFor(game, "A", "old.jar");
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));
        ModStateMigrationCollector firstCollector = new ModStateMigrationCollector();
        ModStateMigrationCollector secondCollector = new ModStateMigrationCollector();

        ObservationSnapshot first = firstCollector.collect(legacy, currentAbsent(), instances);
        ObservationSnapshot second = secondCollector.collect(legacy, currentAbsent(), instances);

        assertEquals(first, second);
        assertEquals(
                firstCollector.plan(legacy, currentAbsent(), instances),
                secondCollector.plan(legacy, currentAbsent(), instances));
    }

    @Test
    void t75PreviousReadFailureDoesNotPolluteNextCollect() throws IOException {
        Path game = createInstance("t75", "A");
        Path isolated = isolatedMods(game, "A");
        Files.writeString(isolated, "not-a-directory", StandardCharsets.UTF_8);
        LegacyModStateCodec.Decoded legacy = legacyFor(game, "A", "old.jar");
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));
        ModStateMigrationCollector collector = new ModStateMigrationCollector();
        ModStateKey isolatedKey = ModStateKey.of(isolated, "old.jar");

        ObservationSnapshot first = collector.collect(legacy, currentAbsent(), instances);
        assertEquals(DiskState.UNAVAILABLE, first.observations().get(isolatedKey));

        Files.delete(isolated);
        write(isolated.resolve("old.jar"), "enabled");
        ObservationSnapshot second = collector.collect(legacy, currentAbsent(), instances);
        MigrationPlan plan = collector.plan(legacy, currentAbsent(), instances);

        assertEquals(DiskState.ENABLED_FILE, second.observations().get(isolatedKey));
        assertFalse(second.observations().containsValue(DiskState.UNAVAILABLE));
        assertCandidate(
                onlyDecision(plan),
                Outcome.CANDIDATE_ENABLED_FILE,
                isolated,
                "old.jar");
    }

    @Test
    void t76CollectDoesNotTouchSettingsOrCreateBackupFiles() throws IOException {
        Path root = temp.resolve("t76");
        Path game = createInstance("t76", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        Path settings = root.resolve("settings.properties");
        write(settings, "sentinel=unchanged\n");
        List<String> before = tree(root);
        RecordingObserver observer = new RecordingObserver();
        CountingAttributesReader reader = new CountingAttributesReader();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer, reader);

        collector.plan(
                legacyFor(game, "A", "old.jar"),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"))
        );

        List<String> after = tree(root);
        assertEquals(before, after);
        assertEquals("sentinel=unchanged\n",
                Files.readString(settings, StandardCharsets.UTF_8));
        assertTrue(reader.readPaths.stream()
                .noneMatch(path -> path.toString().contains("settings.properties")));
        assertTrue(observer.callCounts.keySet().stream()
                .noneMatch(path -> path.toString().contains("settings.properties")));
        assertTrue(after.stream().noneMatch(entry ->
                entry.endsWith(".bak")
                        || entry.endsWith(".tmp")
                        || entry.contains(".migrated")));
    }

    @Test
    void t77FullReadOnlyChainUsesCodecsCollectorAndPlanner() throws IOException {
        Path game = createInstance("t77", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        String instanceKey = key(game, "A");
        LegacyModStateCodec.Decoded legacy = LegacyModStateCodec.decode(
                "{\"" + instanceKey + "\":[\"old.jar\"]}");
        ModStateSnapshotCodec.Decoded current = ModStateSnapshotCodec.decode(
                "{\"version\":1,\"entries\":[]}");
        assertEquals(LegacyModStateCodec.Status.VALID, legacy.status());
        assertEquals(ModStateSnapshotCodec.Status.VALID, current.status());

        MigrationPlan plan = collector().plan(
                legacy, current, List.of(new KnownInstance(game, "A")));

        assertCandidate(
                onlyDecision(plan),
                Outcome.CANDIDATE_ENABLED_FILE,
                sharedMods(game),
                "old.jar");
    }

    @Test
    void t78AllTestDirectoriesCanBeCleanedAfterObservation() throws IOException {
        Path root = temp.resolve("t78");
        Path game = createInstance("t78", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        write(isolatedMods(game, "A").resolve("old.jar.disabled"), "disabled");

        collector().plan(
                legacyFor(game, "A", "old.jar"),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"))
        );
        deleteRecursively(root);

        assertFalse(Files.exists(root));
    }

    @Test
    void t85LossySharedFileAndValidIsolatedFileIsUnresolvedUnavailable() throws IOException {
        Path game = createInstance("t85", "A");
        Path shared = sharedMods(game);
        Path lossy = lossyPathOrSkip(shared, "bad-%FF.jar", "bad-\uFFFD.jar");
        Files.writeString(lossy, "lossy", StandardCharsets.UTF_8);
        write(isolatedMods(game, "A").resolve("bad-\uFFFD.jar"), "enabled");
        String legacyKey = key(game, "A");
        LegacyModStateCodec.Decoded legacy = legacyStates(
                Map.of(legacyKey, List.of("bad-\uFFFD.jar")));
        ModStateMigrationCollector collector = collector();

        ObservationSnapshot snapshot = collector.collect(
                legacy, currentAbsent(), List.of(new KnownInstance(game, "A")));
        assertEquals(DiskState.UNAVAILABLE,
                snapshot.observations().get(ModStateKey.of(shared, "bad-\uFFFD.jar")));
        assertEquals(DiskState.ENABLED_FILE,
                snapshot.observations().get(
                        ModStateKey.of(isolatedMods(game, "A"), "bad-\uFFFD.jar")));

        MigrationPlan plan = collector.plan(
                legacy, currentAbsent(), List.of(new KnownInstance(game, "A")));
        Decision decision = onlyDecision(plan);
        assertUnresolved(decision, Outcome.UNRESOLVED_UNAVAILABLE);
        assertTrue(decision.target().isEmpty());
        assertTrue(plan.candidates().isEmpty());
    }

    @Test
    void t86LossyEntryDoesNotAffectOtherNormalMod() throws IOException {
        Path game = createInstance("t86", "A");
        Path shared = sharedMods(game);
        Path lossy = lossyPathOrSkip(shared, "bad-%FF.jar", "bad-\uFFFD.jar");
        Files.writeString(lossy, "lossy", StandardCharsets.UTF_8);
        write(shared.resolve("normal.jar"), "normal");
        write(isolatedMods(game, "A").resolve("bad-\uFFFD.jar"), "enabled");
        String legacyKey = key(game, "A");
        LegacyModStateCodec.Decoded legacy = legacyStates(Map.of(
                legacyKey, List.of("bad-\uFFFD.jar", "normal.jar")));

        MigrationPlan plan = collector().plan(
                legacy, currentAbsent(), List.of(new KnownInstance(game, "A")));

        assertUnresolved(
                decisionFor(plan, legacyKey, "bad-\uFFFD.jar"),
                Outcome.UNRESOLVED_UNAVAILABLE);
        assertCandidate(
                decisionFor(plan, legacyKey, "normal.jar"),
                Outcome.CANDIDATE_ENABLED_FILE,
                shared,
                "normal.jar");
    }

    @Test
    void t87ExactDuplicateKnownInstanceUsesSingleHistoricalKey() throws IOException {
        Path game = createInstance("t87", "A");
        write(sharedMods(game).resolve("old.jar"), "enabled");
        KnownInstance instance = new KnownInstance(game, "A");
        String legacyKey = key(game, "A");
        RecordingObserver observer = new RecordingObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);

        ObservationSnapshot snapshot = collector.collect(
                legacyStates(Map.of(legacyKey, List.of("old.jar"))),
                currentAbsent(),
                List.of(instance, instance)
        );

        assertEquals(Set.of(legacyKey), snapshot.knownInstances().keySet());
        assertEquals(1, observer.callCount(sharedMods(game)));
        assertEquals(1, observer.callCount(isolatedMods(game, "A")));
    }

    @Test
    void t88TwoDifferentGameDirectoriesProduceIndependentHistoryKeys() throws IOException {
        Path gameOne = createInstance("t88/one", "A");
        Path gameTwo = createInstance("t88/two", "A");
        write(sharedMods(gameOne).resolve("one.jar"), "one");
        write(sharedMods(gameTwo).resolve("two.jar"), "two");
        String keyOne = key(gameOne, "A");
        String keyTwo = key(gameTwo, "A");
        assertNotEquals(keyOne, keyTwo);

        MigrationPlan plan = collector().plan(
                legacyStates(Map.of(
                        keyOne, List.of("one.jar"),
                        keyTwo, List.of("two.jar"))),
                currentAbsent(),
                List.of(new KnownInstance(gameOne, "A"), new KnownInstance(gameTwo, "A"))
        );

        assertEquals(2, plan.decisions().size());
        assertCandidate(
                decisionFor(plan, keyOne, "one.jar"),
                Outcome.CANDIDATE_ENABLED_FILE,
                sharedMods(gameOne),
                "one.jar");
        assertCandidate(
                decisionFor(plan, keyTwo, "two.jar"),
                Outcome.CANDIDATE_ENABLED_FILE,
                sharedMods(gameTwo),
                "two.jar");
    }

    @Test
    void t89CaseVariantPathsMatchHistoryRegardlessOfOrder() throws IOException {
        Path base = temp.resolve("t89");
        Path first = base.resolve("Game");
        Path second = base.resolve("game");
        Assumptions.assumeTrue(
                first.equals(second) && !first.toString().equals(second.toString()),
                "当前平台不具备大小写不敏感 Path 相等语义，无法验证 Windows 历史键回归");
        addInstance(first, "A");
        write(first.resolve("mods").resolve("old.jar"), "enabled");
        String firstKey = key(first, "A");
        String secondKey = key(second, "A");
        assertNotEquals(firstKey, secondKey);
        LegacyModStateCodec.Decoded legacy = legacyStates(
                Map.of(secondKey, List.of("old.jar")));
        List<KnownInstance> forward = List.of(
                new KnownInstance(first, "A"), new KnownInstance(second, "A"));
        List<KnownInstance> reversed = List.of(
                new KnownInstance(second, "A"), new KnownInstance(first, "A"));

        MigrationPlan forwardPlan = collector().plan(legacy, currentAbsent(), forward);
        MigrationPlan reversedPlan = collector().plan(legacy, currentAbsent(), reversed);

        assertEquals(forwardPlan, reversedPlan);
        assertCandidate(
                onlyDecision(forwardPlan),
                Outcome.CANDIDATE_ENABLED_FILE,
                second.resolve("mods"),
                "old.jar");
        assertCandidate(
                onlyDecision(reversedPlan),
                Outcome.CANDIDATE_ENABLED_FILE,
                second.resolve("mods"),
                "old.jar");
    }

    @Test
    void t90BothCaseVariantHistoryKeysKeepDecisionsAndSingleDirectoryObservation()
            throws IOException {
        Path base = temp.resolve("t90");
        Path first = base.resolve("Game");
        Path second = base.resolve("game");
        Assumptions.assumeTrue(
                first.equals(second) && !first.toString().equals(second.toString()),
                "当前平台不具备大小写不敏感 Path 相等语义，无法验证 Windows 历史键回归");
        addInstance(first, "A");
        write(first.resolve("mods").resolve("old.jar"), "enabled");
        String firstKey = key(first, "A");
        String secondKey = key(second, "A");
        assertNotEquals(firstKey, secondKey);
        RecordingObserver observer = new RecordingObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);

        MigrationPlan plan = collector.plan(
                legacyStates(Map.of(
                        firstKey, List.of("old.jar"),
                        secondKey, List.of("old.jar"))),
                currentAbsent(),
                List.of(new KnownInstance(first, "A"), new KnownInstance(second, "A"))
        );

        assertEquals(2, plan.decisions().size());
        Decision firstDecision = decisionFor(plan, firstKey, "old.jar");
        Decision secondDecision = decisionFor(plan, secondKey, "old.jar");
        assertCandidate(
                firstDecision,
                Outcome.CANDIDATE_ENABLED_FILE,
                first.resolve("mods"),
                "old.jar");
        assertCandidate(
                secondDecision,
                Outcome.CANDIDATE_ENABLED_FILE,
                second.resolve("mods"),
                "old.jar");
        assertEquals(firstDecision.target(), secondDecision.target());
        assertEquals(1, observer.callCount(first.resolve("mods")));
        assertEquals(1, observer.callCount(first.resolve("versions/A/mods")));
        assertEquals(2, observer.totalCalls());
    }

    @Test
    void t91IndexByLegacyKeyUsesExactHistoryKeysAndPreservesOrder() {
        Path base = temp.resolve("t91");
        KnownInstance first = new KnownInstance(base.resolve("Game"), "A");
        KnownInstance second = new KnownInstance(base.resolve("game"), "A");
        KnownInstance otherName = new KnownInstance(base.resolve("Game"), "B");
        List<KnownInstance> forward = List.of(first, second, otherName, first);
        List<KnownInstance> reversed = List.of(otherName, second, first);

        Map<String, KnownInstance> forwardIndex =
                ModStateMigrationCollector.indexByLegacyKey(forward);
        Map<String, KnownInstance> reversedIndex =
                ModStateMigrationCollector.indexByLegacyKey(reversed);

        assertEquals(Set.of(
                key(first.gameDirectory(), first.instanceId()),
                key(second.gameDirectory(), second.instanceId()),
                key(otherName.gameDirectory(), otherName.instanceId())
        ), forwardIndex.keySet());
        assertEquals(forwardIndex, reversedIndex);
        assertEquals(first,
                forwardIndex.get(key(first.gameDirectory(), first.instanceId())));
        assertEquals(second,
                forwardIndex.get(key(second.gameDirectory(), second.instanceId())));
        assertEquals(otherName,
                forwardIndex.get(key(otherName.gameDirectory(), otherName.instanceId())));
        assertEquals(1,
                ModStateMigrationCollector.indexByLegacyKey(List.of(first, first)).size());
        assertTrue(ModStateMigrationCollector.indexByLegacyKey(List.of()).isEmpty());
    }

    @Test
    void extraCollectorSymlinkExistingTargetFailsWithoutSkip() throws IOException {
        Path root = temp.resolve("extra-collector-symlink-existing");
        Path existing = root.resolve("existing.jar");
        write(existing, "existing");
        Path target = root.resolve("target.jar");
        write(target, "target");

        ensureSymbolicLinkSupport(root);
        assertThrows(FileAlreadyExistsException.class,
                () -> createVerifiedSymbolicLink(existing, target));
    }

    @Test
    void extraCollectorSymlinkParentFileFailsWithoutSkip() throws IOException {
        Path root = temp.resolve("extra-collector-symlink-parent");
        Path parentFile = root.resolve("parent-file");
        write(parentFile, "not-a-directory");
        Path target = root.resolve("target.jar");
        write(target, "target");

        assertThrows(FileAlreadyExistsException.class,
                () -> createSymbolicLinkOrSkip(parentFile.resolve("link.jar"), target));
    }

    @Test
    void extraModpackMarkerSymlinkStopsCollection() throws IOException {
        Path game = createInstance("extra-marker-symlink", "A");
        Path external = temp.resolve("extra-marker-symlink/external-marker.json");
        write(external, "{}");
        Path marker = game.resolve("versions/A").resolve(GameDataLayout.MODPACK_MARKER_FILE);
        createSymbolicLinkOrSkip(marker, external);
        NoDiskObserver observer = new NoDiskObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);

        IOException failure = assertThrows(IOException.class, () -> collector.collect(
                legacyFor(game, "A", "old.jar"),
                currentAbsent(),
                List.of(new KnownInstance(game, "A"))
        ));

        assertTrue(failure.getMessage().contains("整合包标记"));
        assertEquals(0, observer.calls);
    }

    @Test
    void extraControlledLayoutSymlinksStopCollection() throws IOException {
        Path root = temp.resolve("extra-layout-symlinks");

        Path gameLinkTarget = createInstance("extra-layout-symlinks/game-target", "A");
        Path gameLink = root.resolve("game-link");
        createSymbolicLinkOrSkip(gameLink, gameLinkTarget);
        assertSymlinkFailure(gameLink, "A");

        Path versionsGame = root.resolve("versions-game");
        Files.createDirectories(versionsGame);
        Path realVersions = root.resolve("real-versions");
        write(realVersions.resolve("A/A.json"), "{}");
        createSymbolicLinkOrSkip(versionsGame.resolve("versions"), realVersions);
        assertSymlinkFailure(versionsGame, "A");

        Path instanceGame = root.resolve("instance-game");
        Files.createDirectories(instanceGame.resolve("versions"));
        Path realInstance = root.resolve("real-instance");
        write(realInstance.resolve("A.json"), "{}");
        createSymbolicLinkOrSkip(instanceGame.resolve("versions/A"), realInstance);
        assertSymlinkFailure(instanceGame, "A");

        Path jsonGame = root.resolve("json-game");
        Files.createDirectories(jsonGame.resolve("versions/A"));
        Path realJson = root.resolve("real-A.json");
        write(realJson, "{}");
        createSymbolicLinkOrSkip(jsonGame.resolve("versions/A/A.json"), realJson);
        assertSymlinkFailure(jsonGame, "A");
    }

    private MigrationPlan planSingle(Path game, String instanceId, String fileName)
            throws IOException {
        return collector().plan(
                legacyFor(game, instanceId, fileName),
                currentAbsent(),
                List.of(new KnownInstance(game, instanceId))
        );
    }

    private static ModStateMigrationCollector collector() {
        return new ModStateMigrationCollector();
    }

    private Path createInstance(String name, String instanceId) throws IOException {
        Path game = temp.resolve(name).resolve("game");
        addInstance(game, instanceId);
        return game;
    }

    private static void addInstance(Path game, String instanceId) throws IOException {
        Path version = game.resolve("versions").resolve(instanceId);
        Files.createDirectories(version);
        Files.writeString(version.resolve(instanceId + ".json"), "{}", StandardCharsets.UTF_8);
    }

    private static Path sharedMods(Path game) {
        return game.resolve("mods");
    }

    private static Path isolatedMods(Path game, String instanceId) {
        return game.resolve("versions").resolve(instanceId).resolve("mods");
    }

    private static String key(Path game, String instanceId) {
        return SettingsCodec.instanceKey(game, instanceId);
    }

    private LegacyModStateCodec.Decoded legacyFor(
            Path game, String instanceId, String fileName) {
        return legacyStates(Map.of(key(game, instanceId), List.of(fileName)));
    }

    private static LegacyModStateCodec.Decoded legacyStates(
            Map<String, List<String>> states
    ) {
        return new LegacyModStateCodec.Decoded(
                LegacyModStateCodec.Status.VALID, states, List.of());
    }

    private static LegacyModStateCodec.Decoded legacyPartial(
            Map<String, List<String>> states
    ) {
        return new LegacyModStateCodec.Decoded(
                LegacyModStateCodec.Status.PARTIAL, states, List.of("历史配置部分损坏"));
    }

    private static LegacyModStateCodec.Decoded legacyInvalid() {
        return new LegacyModStateCodec.Decoded(
                LegacyModStateCodec.Status.INVALID, Map.of(), List.of("历史配置损坏"));
    }

    private static LegacyModStateCodec.Decoded legacyAbsent() {
        return new LegacyModStateCodec.Decoded(
                LegacyModStateCodec.Status.ABSENT, Map.of(), List.of());
    }

    private static ModStateSnapshotCodec.Decoded currentAbsent() {
        return new ModStateSnapshotCodec.Decoded(
                ModStateSnapshotCodec.Status.ABSENT, Optional.empty(), List.of());
    }

    private static ModStateSnapshotCodec.Decoded currentValid(ModStateSnapshot snapshot) {
        return new ModStateSnapshotCodec.Decoded(
                ModStateSnapshotCodec.Status.VALID, Optional.of(snapshot), List.of());
    }

    private static ModStateSnapshotCodec.Decoded currentInvalid() {
        return new ModStateSnapshotCodec.Decoded(
                ModStateSnapshotCodec.Status.INVALID, Optional.empty(), List.of("新配置损坏"));
    }

    private static ModStateSnapshotCodec.Decoded currentUnsupported() {
        return new ModStateSnapshotCodec.Decoded(
                ModStateSnapshotCodec.Status.UNSUPPORTED_VERSION,
                Optional.empty(),
                List.of("新配置版本不支持"));
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static BasicFileAttributes realAttributes(Path path) throws IOException {
        return Files.readAttributes(
                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static Path lossyPathOrSkip(
            Path directory,
            String rawFileName,
            String expectedDisplayName
    ) throws IOException {
        Files.createDirectories(directory);
        Path path;
        try {
            path = Path.of(URI.create(directory.toUri().toASCIIString() + rawFileName));
        } catch (IllegalArgumentException | FileSystemNotFoundException | SecurityException e) {
            Assumptions.assumeTrue(false,
                    "当前平台无法构造不可无损表示的路径: " + e.getMessage());
            return null;
        }
        Path fileName = Objects.requireNonNull(path.getFileName(), "fileName");
        String displayName = fileName.toString();
        if (fileName.equals(Path.of(displayName))) {
            Assumptions.assumeTrue(false,
                    "当前平台将目录条目无损表示为字符串，无法复现不可无损文件名");
        }
        assertNotEquals(fileName, Path.of(displayName));
        assertEquals(expectedDisplayName, displayName);
        return path;
    }

    private static void assertSymlinkFailure(Path game, String instanceId) {
        NoDiskObserver observer = new NoDiskObserver();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(observer);
        IOException failure = assertThrows(IOException.class, () -> collector.collect(
                legacyStates(Map.of(key(game, instanceId), List.of("old.jar"))),
                currentAbsent(),
                List.of(new KnownInstance(game, instanceId))
        ));
        assertTrue(failure.getMessage().contains("符号链接"), failure.getMessage());
        assertEquals(0, observer.calls);
    }

    private static void createSymbolicLinkOrSkip(Path link, Path target) throws IOException {
        Files.createDirectories(link.getParent());
        ensureSymbolicLinkSupport(link.getParent());
        createVerifiedSymbolicLink(link, target);
    }

    private static void createVerifiedSymbolicLink(Path link, Path target) throws IOException {
        Files.createSymbolicLink(link, target.toAbsolutePath());
    }

    private static void ensureSymbolicLinkSupport(Path parent) throws IOException {
        Path probeDirectory = Files.createTempDirectory(parent, ".symlink-probe-");
        Path probeTarget = probeDirectory.resolve("target");
        Path probeLink = probeDirectory.resolve("link");
        try {
            Files.writeString(probeTarget, "probe", StandardCharsets.UTF_8);
            try {
                Files.createSymbolicLink(probeLink, probeTarget);
            } catch (UnsupportedOperationException e) {
                Assumptions.assumeTrue(false, "文件系统不支持符号链接: " + e.getMessage());
                return;
            } catch (AccessDeniedException e) {
                Assumptions.assumeTrue(false, "当前平台不允许创建符号链接: " + e.getMessage());
                return;
            } catch (SecurityException e) {
                Assumptions.assumeTrue(false,
                        "平台安全策略禁止创建符号链接: " + e.getMessage());
                return;
            } catch (FileSystemException e) {
                if (isKnownSymlinkUnsupportedReason(e.getReason())) {
                    Assumptions.assumeTrue(false,
                            "当前平台或文件系统不支持符号链接: " + e.getReason());
                    return;
                }
                throw e;
            }
        } finally {
            Files.deleteIfExists(probeLink);
            Files.deleteIfExists(probeTarget);
            Files.deleteIfExists(probeDirectory);
        }
    }

    private static boolean isKnownSymlinkUnsupportedReason(String reason) {
        if (reason == null) {
            return false;
        }
        return switch (reason) {
            case "Operation not permitted",
                    "Operation not supported",
                    "Function not implemented",
                    "A required privilege is not held by the client",
                    "The request is not supported" -> true;
            default -> false;
        };
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        Throwable current = error;
        while (current != null) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static Decision decisionFor(MigrationPlan plan, String key, String fileName) {
        for (Decision decision : plan.decisions()) {
            if (decision.legacyInstanceKey().equals(key)
                    && decision.legacyFileName().equals(fileName)) {
                return decision;
            }
        }
        throw new AssertionError("未找到决策: " + key + " / " + fileName);
    }

    private static Decision onlyDecision(MigrationPlan plan) {
        assertEquals(PlanStatus.READY, plan.status());
        assertEquals(1, plan.decisions().size());
        return plan.decisions().get(0);
    }

    private static void assertBlocked(MigrationPlan plan, PlanStatus expected) {
        assertEquals(expected, plan.status());
        assertTrue(plan.isBlocked());
        assertTrue(plan.decisions().isEmpty());
        assertTrue(plan.candidates().isEmpty());
        assertFalse(plan.hasUnresolved());
    }

    private static void assertCandidate(
            Decision decision,
            Outcome outcome,
            Path directory,
            String fileName
    ) {
        assertEquals(outcome, decision.outcome());
        assertEquals(Optional.of(ModStateKey.of(directory, fileName)), decision.target());
        assertTrue(decision.isCandidate());
        assertFalse(decision.isUnresolved());
        assertFalse(decision.keepsExplicitState());
    }

    private static void assertKeepExplicit(
            Decision decision,
            Outcome outcome,
            ModStateKey target
    ) {
        assertEquals(outcome, decision.outcome());
        assertEquals(Optional.of(target), decision.target());
        assertTrue(decision.keepsExplicitState());
        assertFalse(decision.isCandidate());
        assertFalse(decision.isUnresolved());
    }

    private static void assertUnresolved(Decision decision, Outcome outcome) {
        assertEquals(outcome, decision.outcome());
        assertTrue(decision.target().isEmpty());
        assertTrue(decision.isUnresolved());
        assertFalse(decision.isCandidate());
        assertFalse(decision.keepsExplicitState());
    }

    private static List<String> tree(Path root) throws IOException {
        List<String> result = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.toList()) {
                String relative = root.relativize(path).toString();
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    result.add("D:" + relative);
                } else {
                    result.add("F:" + relative + ":"
                            + Files.readString(path, StandardCharsets.UTF_8));
                }
            }
        }
        result.sort(String::compareTo);
        return result;
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static final class RecordingObserver
            implements ModStateMigrationCollector.ModDirectoryObserver {
        private final ModStateDiskObserver delegate = new ModStateDiskObserver();
        private final Map<Path, Integer> callCounts = new LinkedHashMap<>();
        private final Map<Path, Set<String>> requestedNames = new LinkedHashMap<>();
        private int totalCalls;

        @Override
        public Map<ModStateKey, DiskState> observe(
                Path modsDirectory,
                Set<String> baseFileNames
        ) {
            totalCalls++;
            callCounts.merge(modsDirectory, 1, Integer::sum);
            requestedNames.put(modsDirectory, Set.copyOf(baseFileNames));
            return delegate.observe(modsDirectory, baseFileNames);
        }

        private int callCount(Path directory) {
            return callCounts.getOrDefault(directory, 0);
        }

        private int totalCalls() {
            return totalCalls;
        }
    }

    private static final class CountingAttributesReader
            implements ModStateDiskObserver.AttributesReader {
        private final List<Path> readPaths = new ArrayList<>();

        @Override
        public BasicFileAttributes readAttributes(Path path) throws IOException {
            readPaths.add(path);
            return realAttributes(path);
        }
    }

    private static final class NoDiskObserver
            implements ModStateMigrationCollector.ModDirectoryObserver {
        private int calls;

        @Override
        public Map<ModStateKey, DiskState> observe(
                Path modsDirectory,
                Set<String> baseFileNames
        ) {
            calls++;
            throw new AssertionError("不应观察目录: " + modsDirectory);
        }
    }

    private static final class NoDiskAttributesReader
            implements ModStateDiskObserver.AttributesReader {
        private int calls;

        @Override
        public BasicFileAttributes readAttributes(Path path) {
            calls++;
            throw new AssertionError("不应读取属性: " + path);
        }
    }
}
