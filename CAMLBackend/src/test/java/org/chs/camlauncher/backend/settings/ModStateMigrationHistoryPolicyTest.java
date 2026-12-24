package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.settings.ModStateMigrationCollector.KnownInstance;
import org.chs.camlauncher.backend.settings.ModStateMigrationHistoryPolicy.PendingLegacy;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Decision;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.DiskState;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.MigrationPlan;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Outcome;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.PlanStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateMigrationHistoryPolicyTest {
    @TempDir
    Path temp;

    @Test
    void t01AbsentLegacyProducesEmptyPending() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyAbsent(), ModStateMigrationHistory.empty());

        assertEquals(LegacyModStateCodec.Status.ABSENT,
                selection.pending().status());
        assertTrue(selection.pending().states().isEmpty());
        assertTrue(selection.invalid().isEmpty());
    }

    @Test
    void t02ValidEmptyLegacyProducesEmptyPending() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of()), ModStateMigrationHistory.empty());

        assertEquals(LegacyModStateCodec.Status.VALID,
                selection.pending().status());
        assertTrue(selection.pending().states().isEmpty());
        assertTrue(selection.invalid().isEmpty());
    }

    @Test
    void t03WithoutHistoryAllValidRecordsRemain() {
        Map<String, List<String>> states = new LinkedHashMap<>();
        states.put("instance-a", List.of("a.jar", "b.jar"));
        states.put("instance-b", List.of("a.jar"));

        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(states), ModStateMigrationHistory.empty());

        assertEquals(states, selection.pending().states());
        assertTrue(selection.invalid().isEmpty());
    }

    @Test
    void t04ProcessedHistoryIdentityIsExcluded() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", List.of("old.jar", "keep.jar"))),
                history(entry("instance-a", "old.jar")));

        assertEquals(Map.of("instance-a", List.of("keep.jar")),
                selection.pending().states());
        assertTrue(selection.invalid().isEmpty());
    }

    @Test
    void t05AllProcessedLeavesEmptyPending() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", List.of("old.jar"))),
                history(entry("instance-a", "old.jar")));

        assertTrue(selection.pending().states().isEmpty());
        assertTrue(selection.invalid().isEmpty());
    }

    @Test
    void t06PartiallyProcessedKeepsOnlyUnprocessedRecords() {
        Map<String, List<String>> states = new LinkedHashMap<>();
        states.put("instance-a", List.of("a.jar", "b.jar"));
        states.put("instance-b", List.of("c.jar"));

        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(states),
                history(
                        entry("instance-a", "a.jar"),
                        entry("instance-b", "c.jar")));

        assertEquals(Map.of("instance-a", List.of("b.jar")),
                selection.pending().states());
    }

    @Test
    void t07DuplicateFileNameInSameInstanceKeptOnce() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", List.of("old.jar", "old.jar"))),
                ModStateMigrationHistory.empty());

        assertEquals(Map.of("instance-a", List.of("old.jar")),
                selection.pending().states());
    }

    @Test
    void t08DifferentInstancesWithSameFileNameAreNotMerged() {
        Map<String, List<String>> states = new LinkedHashMap<>();
        states.put("instance-a", List.of("old.jar"));
        states.put("instance-b", List.of("old.jar"));

        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(states), history(entry("instance-a", "old.jar")));

        assertEquals(Map.of("instance-b", List.of("old.jar")),
                selection.pending().states());
    }

    @Test
    void t09DifferentFileNamesInSameInstanceAreKeptSeparately() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", List.of("a.jar", "b.jar"))),
                ModStateMigrationHistory.empty());

        assertEquals(Map.of("instance-a", List.of("a.jar", "b.jar")),
                selection.pending().states());
    }

    @Test
    void t10CaseDifferentFileNamesRemainDifferent() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", List.of("Old.jar", "old.jar"))),
                history(entry("instance-a", "Old.jar")));

        assertEquals(Map.of("instance-a", List.of("old.jar")),
                selection.pending().states());
    }

    @Test
    void t11UnicodeComposedAndPrecomposedIdentitiesRemainDifferent() {
        LegacyModEntryKey composed = entry("instance-a", "\u00e9.jar");
        LegacyModEntryKey decomposed = entry("instance-a", "e\u0301.jar");
        assertNotEquals(composed, decomposed);

        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", List.of("\u00e9.jar", "e\u0301.jar"))),
                history(composed));

        assertEquals(Map.of("instance-a", List.of("e\u0301.jar")),
                selection.pending().states());
    }

    @Test
    void t12UnknownButValidInstanceKeyIsPreservedVerbatim() {
        String unknownKey = "unknown-中文-😀-{\"k\":1}";

        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of(unknownKey, List.of("old.jar"))),
                ModStateMigrationHistory.empty());

        assertEquals(Map.of(unknownKey, List.of("old.jar")),
                selection.pending().states());
    }

    @Test
    void t13PartialAndInvalidLegacyAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> ModStateMigrationHistoryPolicy.selectPending(
                        new LegacyModStateCodec.Decoded(
                                LegacyModStateCodec.Status.PARTIAL,
                                Map.of(),
                                List.of("部分损坏")),
                        ModStateMigrationHistory.empty()));
        assertThrows(IllegalArgumentException.class,
                () -> ModStateMigrationHistoryPolicy.selectPending(
                        new LegacyModStateCodec.Decoded(
                                LegacyModStateCodec.Status.INVALID,
                                Map.of(),
                                List.of("损坏")),
                        ModStateMigrationHistory.empty()));
    }

    @Test
    void t14OriginalLegacyStatesAreNotModified() {
        Map<String, List<String>> states = new LinkedHashMap<>();
        states.put("instance-a", new ArrayList<>(List.of("old.jar", "keep.jar")));
        LegacyModStateCodec.Decoded legacy = legacyValid(states);
        Map<String, List<String>> before = new LinkedHashMap<>();
        legacy.states().forEach((key, value) -> before.put(key, List.copyOf(value)));

        ModStateMigrationHistoryPolicy.selectPending(
                legacy, history(entry("instance-a", "old.jar")));

        assertEquals(before, legacy.states());
        assertEquals(List.of("old.jar", "keep.jar"),
                states.get("instance-a"));
    }

    @Test
    void t15OriginalHistoryIsNotModified() {
        ModStateMigrationHistory original = history(
                entry("instance-a", "old.jar"));
        Set<LegacyModEntryKey> before = new LinkedHashSet<>(original.processed());

        ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", List.of("old.jar"))), original);

        assertEquals(before, original.processed());
    }

    @Test
    void t16PendingLegacyInternalCollectionsAreUnmodifiable() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", List.of("C:old.jar"))),
                ModStateMigrationHistory.empty());
        assertEquals(1, selection.invalid().size());

        assertThrows(UnsupportedOperationException.class,
                () -> selection.invalid().add(selection.invalid().get(0)));
        assertThrows(UnsupportedOperationException.class,
                () -> selection.pending().states().put(
                        "instance-b", List.of("b.jar")));
        assertThrows(UnsupportedOperationException.class,
                () -> selection.pending().problems().add("x"));
    }

    @Test
    void t17WindowsDriveHistoryNameIsDeferredSeparately() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", List.of("C:old.jar"))),
                ModStateMigrationHistory.empty());

        assertTrue(selection.pending().states().isEmpty());
        assertInvalid(selection.invalid(), "instance-a", "C:old.jar");
    }

    @Test
    void t18TabInHistoryFileNameIsDeferredSeparately() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", List.of("old\t.jar"))),
                ModStateMigrationHistory.empty());

        assertTrue(selection.pending().states().isEmpty());
        assertInvalid(selection.invalid(), "instance-a", "old\t.jar");
    }

    @Test
    void t19FullWidthSpacePrefixFileNameIsDeferredSeparately() {
        String fileName = "\u3000old.jar";
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", List.of(fileName))),
                ModStateMigrationHistory.empty());

        assertTrue(selection.pending().states().isEmpty());
        assertInvalid(selection.invalid(), "instance-a", fileName);
    }

    @Test
    void t20NulControlInvalidSuffixAndSeparatorsAreDeferred() {
        List<String> invalidNames = List.of(
                "old\0.jar",
                "old\u0001.jar",
                "old.txt",
                "dir/old.jar",
                "dir\\old.jar");

        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", invalidNames)),
                ModStateMigrationHistory.empty());

        assertTrue(selection.pending().states().isEmpty());
        assertEquals(invalidNames.size(), selection.invalid().size());
        for (int index = 0; index < invalidNames.size(); index++) {
            assertInvalid(selection.invalid().get(index),
                    "instance-a", invalidNames.get(index));
        }
    }

    @Test
    void t21BlankOrInvalidInstanceKeysAreDeferred() {
        List<String> invalidKeys = List.of("", "   ", "bad\0key");
        Map<String, List<String>> states = new LinkedHashMap<>();
        for (String key : invalidKeys) {
            states.put(key, List.of("old.jar"));
        }

        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(states), ModStateMigrationHistory.empty());

        assertTrue(selection.pending().states().isEmpty());
        assertEquals(invalidKeys.size(), selection.invalid().size());
        for (int index = 0; index < invalidKeys.size(); index++) {
            assertInvalid(selection.invalid().get(index),
                    invalidKeys.get(index), "old.jar");
        }
    }

    @Test
    void t22DuplicateInvalidIdentityProducesSingleDeferredDecision() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a",
                        List.of("C:old.jar", "C:old.jar"))),
                ModStateMigrationHistory.empty());

        assertEquals(1, selection.invalid().size());
        assertInvalid(selection.invalid(), "instance-a", "C:old.jar");
    }

    @Test
    void t23MixedLegalAndIllegalRecordsKeepLegalOnes() {
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a",
                        List.of("ok.jar", "C:old.jar", "other.jar"))),
                ModStateMigrationHistory.empty());

        assertEquals(Map.of("instance-a", List.of("ok.jar", "other.jar")),
                selection.pending().states());
        assertInvalid(selection.invalid(), "instance-a", "C:old.jar");
    }

    @Test
    void t24IllegalInstanceKeyDoesNotAffectLegalInstanceWithSameFile() {
        Map<String, List<String>> states = new LinkedHashMap<>();
        states.put("   ", List.of("shared.jar"));
        states.put("instance-b", List.of("shared.jar"));

        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(states), ModStateMigrationHistory.empty());

        assertEquals(Map.of("instance-b", List.of("shared.jar")),
                selection.pending().states());
        assertInvalid(selection.invalid(), "   ", "shared.jar");
    }

    @Test
    void t25NonAsciiNonDrivePrefixesRemainValidInHistoryPolicy() {
        List<String> names = List.of(
                "中:old.jar",
                "é:old.jar",
                "Ω:old.jar",
                "Ａ:old.jar",
                "𐐀:old.jar");

        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", names)),
                ModStateMigrationHistory.empty());

        assertEquals(Map.of("instance-a", names),
                selection.pending().states());
        assertTrue(selection.invalid().isEmpty());
    }

    @Test
    void t26InvalidIdentityNeverReachesCollectorRequestedNames()
            throws IOException {
        Path game = createInstance("t26/game", "A");
        KnownInstance instance = new KnownInstance(game, "A");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of(instanceKey,
                        List.of("C:old.jar", "ok.jar"))),
                ModStateMigrationHistory.empty());
        Map<Path, Set<String>> requested = new LinkedHashMap<>();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(
                (directory, names) -> {
                    requested.put(directory, Set.copyOf(names));
                    Map<ModStateKey, DiskState> result = new LinkedHashMap<>();
                    for (String name : names) {
                        result.put(ModStateKey.of(directory, name),
                                DiskState.MISSING);
                    }
                    return result;
                });

        collector.plan(selection.pending(), currentAbsent(), List.of(instance));

        assertEquals(2, requested.size());
        for (Set<String> names : requested.values()) {
            assertEquals(Set.of("ok.jar"), names);
            assertFalse(names.contains("C:old.jar"));
        }
    }

    @Test
    void t27AllIllegalRecordsCauseZeroObservationCalls() throws IOException {
        Path game = createInstance("t27/game", "A");
        KnownInstance instance = new KnownInstance(game, "A");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of(instanceKey, List.of("C:old.jar"))),
                ModStateMigrationHistory.empty());
        AtomicInteger calls = new AtomicInteger();
        ModStateMigrationCollector collector = new ModStateMigrationCollector(
                (directory, names) -> {
                    calls.incrementAndGet();
                    return Map.of();
                });

        MigrationPlan plan = collector.plan(
                selection.pending(), currentAbsent(), List.of(instance));

        assertEquals(0, calls.get());
        assertTrue(plan.decisions().isEmpty());
    }

    @Test
    void t28InvalidFileNamesArePreservedVerbatim() {
        List<String> names = List.of(" old.jar ", "old\0.jar", "\u3000old.jar");
        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", names)),
                ModStateMigrationHistory.empty());

        assertEquals(names, selection.invalid().stream()
                .map(Decision::legacyFileName).toList());
    }

    @Test
    void t29IncludeInvalidMergesAndSortsDeterministically() {
        Decision candidateB = new Decision(
                "instance-b", "b.jar", Outcome.CANDIDATE_DISABLED_FILE,
                Optional.of(ModStateKey.of(
                        temp.resolve("t29/mods").toAbsolutePath(), "b.jar")));
        Decision candidateA = new Decision(
                "instance-a", "z.jar", Outcome.CANDIDATE_DISABLED_FILE,
                Optional.of(ModStateKey.of(
                        temp.resolve("t29/mods").toAbsolutePath(), "z.jar")));
        Decision invalidB = new Decision(
                "instance-b", "C:old.jar", Outcome.UNRESOLVED_INVALID_NAME,
                Optional.empty());
        Decision invalidA = new Decision(
                "instance-a", "C:old.jar", Outcome.UNRESOLVED_INVALID_NAME,
                Optional.empty());
        MigrationPlan observed = new MigrationPlan(
                PlanStatus.READY, List.of(candidateB, candidateA));

        MigrationPlan merged = ModStateMigrationHistoryPolicy.includeInvalid(
                observed, List.of(invalidB, invalidA));
        MigrationPlan reordered = ModStateMigrationHistoryPolicy.includeInvalid(
                observed, List.of(invalidA, invalidB));

        assertEquals(merged, reordered);
        assertEquals(List.of(
                "instance-a/C:old.jar",
                "instance-a/z.jar",
                "instance-b/C:old.jar",
                "instance-b/b.jar"),
                merged.decisions().stream()
                        .map(d -> d.legacyInstanceKey()
                                + "/" + d.legacyFileName())
                        .toList());
        assertEquals(2, observed.decisions().size());
    }

    @Test
    void t30IncludeInvalidRejectsBlockedPlanAndNonInvalidDecisions() {
        Decision candidate = new Decision(
                "instance-a", "a.jar", Outcome.CANDIDATE_DISABLED_FILE,
                Optional.of(ModStateKey.of(
                        temp.resolve("t30/mods").toAbsolutePath(), "a.jar")));
        Decision notInvalid = new Decision(
                "instance-a", "missing.jar", Outcome.UNRESOLVED_MISSING,
                Optional.empty());
        MigrationPlan ready = new MigrationPlan(PlanStatus.READY, List.of(candidate));
        MigrationPlan blocked = new MigrationPlan(
                PlanStatus.BLOCKED_HISTORY_INVALID, List.of());

        assertThrows(IllegalArgumentException.class,
                () -> ModStateMigrationHistoryPolicy.includeInvalid(
                        ready, List.of(notInvalid)));
        assertThrows(IllegalArgumentException.class,
                () -> ModStateMigrationHistoryPolicy.includeInvalid(
                        blocked, List.of()));
    }

    @Test
    void t31CandidateDisabledFileGeneratesCredential() {
        ModStateMigrationHistory additions =
                ModStateMigrationHistoryPolicy.additionsFor(planOf(
                        targeted("instance-a", "old.jar",
                                Outcome.CANDIDATE_DISABLED_FILE)));

        assertEquals(Set.of(entry("instance-a", "old.jar")),
                additions.processed());
    }

    @Test
    void t32KeepExplicitEnabledGeneratesCredential() {
        ModStateMigrationHistory additions =
                ModStateMigrationHistoryPolicy.additionsFor(planOf(
                        targeted("instance-a", "old.jar",
                                Outcome.KEEP_EXPLICIT_ENABLED)));

        assertEquals(Set.of(entry("instance-a", "old.jar")),
                additions.processed());
    }

    @Test
    void t33KeepExplicitDisabledGeneratesCredential() {
        ModStateMigrationHistory additions =
                ModStateMigrationHistoryPolicy.additionsFor(planOf(
                        targeted("instance-a", "old.jar",
                                Outcome.KEEP_EXPLICIT_DISABLED)));

        assertEquals(Set.of(entry("instance-a", "old.jar")),
                additions.processed());
    }

    @Test
    void t34CandidateEnabledFileGeneratesNoCredential() {
        ModStateMigrationHistory additions =
                ModStateMigrationHistoryPolicy.additionsFor(planOf(
                        targeted("instance-a", "old.jar",
                                Outcome.CANDIDATE_ENABLED_FILE)));

        assertTrue(additions.isEmpty());
    }

    @Test
    void t35AllUnresolvedOutcomesGenerateNoCredential() {
        List<Decision> decisions = List.of(
                unresolved("instance-a", "a.jar",
                        Outcome.UNRESOLVED_UNKNOWN_INSTANCE),
                unresolved("instance-a", "b.jar",
                        Outcome.UNRESOLVED_INVALID_NAME),
                unresolved("instance-a", "c.jar",
                        Outcome.UNRESOLVED_MISSING),
                unresolved("instance-a", "d.jar",
                        Outcome.UNRESOLVED_AMBIGUOUS),
                unresolved("instance-a", "e.jar",
                        Outcome.UNRESOLVED_CONFLICT),
                unresolved("instance-a", "f.jar",
                        Outcome.UNRESOLVED_UNAVAILABLE));

        ModStateMigrationHistory additions =
                ModStateMigrationHistoryPolicy.additionsFor(
                        new MigrationPlan(PlanStatus.READY, decisions));

        assertTrue(additions.isEmpty());
    }

    @Test
    void t36InvalidNameDecisionDoesNotBreakAdditionsFor() {
        ModStateMigrationHistory additions =
                ModStateMigrationHistoryPolicy.additionsFor(planOf(
                        unresolved("invalid-instance", "C:old.jar",
                                Outcome.UNRESOLVED_INVALID_NAME)));

        assertTrue(additions.isEmpty());
    }

    @Test
    void t37DifferentHistoryIdentitiesMappingToOneTargetGenerateTwoCredentials() {
        ModStateKey target = ModStateKey.of(
                temp.resolve("t37/mods").toAbsolutePath(), "shared.jar");
        MigrationPlan plan = new MigrationPlan(PlanStatus.READY, List.of(
                new Decision("instance-a", "shared.jar",
                        Outcome.CANDIDATE_DISABLED_FILE, Optional.of(target)),
                new Decision("instance-b", "shared.jar",
                        Outcome.CANDIDATE_DISABLED_FILE, Optional.of(target))));

        ModStateMigrationHistory additions =
                ModStateMigrationHistoryPolicy.additionsFor(plan);

        assertEquals(Set.of(
                entry("instance-a", "shared.jar"),
                entry("instance-b", "shared.jar")), additions.processed());
    }

    @Test
    void t38DuplicateDecisionsProduceNoDuplicateCredentials() {
        Decision decision = targeted("instance-a", "old.jar",
                Outcome.CANDIDATE_DISABLED_FILE);
        MigrationPlan plan = new MigrationPlan(
                PlanStatus.READY, List.of(decision, decision));

        ModStateMigrationHistory additions =
                ModStateMigrationHistoryPolicy.additionsFor(plan);

        assertEquals(1, additions.size());
    }

    @Test
    void t39BlockedPlanRejectsAdditionsFor() {
        MigrationPlan blocked = new MigrationPlan(
                PlanStatus.BLOCKED_HISTORY_UNSUPPORTED, List.of());

        assertThrows(IllegalArgumentException.class,
                () -> ModStateMigrationHistoryPolicy.additionsFor(blocked));
    }

    @Test
    void t40FiveThousandRecordsFilterAndGenerateCredentials() {
        int total = 5000;
        List<String> fileNames = new ArrayList<>(total);
        Set<LegacyModEntryKey> alreadyProcessed = new LinkedHashSet<>();
        for (int index = 0; index < total; index++) {
            String fileName = "mod-" + index + ".jar";
            fileNames.add(fileName);
            if (index % 2 == 0) {
                alreadyProcessed.add(entry("instance-a", fileName));
            }
        }
        ModStateMigrationHistory history =
                ModStateMigrationHistory.of(alreadyProcessed);

        PendingLegacy selection = ModStateMigrationHistoryPolicy.selectPending(
                legacyValid(Map.of("instance-a", fileNames)), history);

        assertEquals(total / 2, selection.pending().states()
                .get("instance-a").size());
        List<Decision> decisions = new ArrayList<>();
        for (String fileName : selection.pending().states().get("instance-a")) {
            decisions.add(new Decision(
                    "instance-a",
                    fileName,
                    Outcome.CANDIDATE_DISABLED_FILE,
                    Optional.of(ModStateKey.of(
                            temp.resolve("t40/mods").toAbsolutePath(), fileName))));
        }
        ModStateMigrationHistory additions =
                ModStateMigrationHistoryPolicy.additionsFor(
                        new MigrationPlan(PlanStatus.READY, decisions));

        assertEquals(total / 2, additions.size());
        for (int index = 1; index < total; index += 2) {
            assertTrue(additions.contains(
                    entry("instance-a", "mod-" + index + ".jar")));
        }
    }

    private Path createInstance(String relativeName, String instanceId)
            throws IOException {
        Path game = temp.resolve(relativeName);
        Path version = game.resolve("versions").resolve(instanceId);
        Files.createDirectories(version);
        Files.writeString(version.resolve(instanceId + ".json"), "{}",
                StandardCharsets.UTF_8);
        return game;
    }

    private static LegacyModStateCodec.Decoded legacyAbsent() {
        return new LegacyModStateCodec.Decoded(
                LegacyModStateCodec.Status.ABSENT, Map.of(), List.of());
    }

    private static LegacyModStateCodec.Decoded legacyValid(
            Map<String, List<String>> states
    ) {
        return new LegacyModStateCodec.Decoded(
                LegacyModStateCodec.Status.VALID, states, List.of());
    }

    private static ModStateSnapshotCodec.Decoded currentAbsent() {
        return new ModStateSnapshotCodec.Decoded(
                ModStateSnapshotCodec.Status.ABSENT,
                Optional.empty(),
                List.of());
    }

    private static LegacyModEntryKey entry(String instanceKey, String fileName) {
        return new LegacyModEntryKey(instanceKey, fileName);
    }

    private static ModStateMigrationHistory history(LegacyModEntryKey... entries) {
        return ModStateMigrationHistory.of(Set.of(entries));
    }

    private Decision targeted(
            String instanceKey,
            String fileName,
            Outcome outcome
    ) {
        ModStateKey target = ModStateKey.of(
                temp.resolve("policy-target-mods").toAbsolutePath(), fileName);
        return new Decision(
                instanceKey,
                fileName,
                outcome,
                Optional.of(target));
    }

    private static Decision unresolved(
            String instanceKey,
            String fileName,
            Outcome outcome
    ) {
        return new Decision(
                instanceKey, fileName, outcome, Optional.empty());
    }

    private static MigrationPlan planOf(Decision... decisions) {
        return new MigrationPlan(PlanStatus.READY, List.of(decisions));
    }

    private static void assertInvalid(
            List<Decision> invalid,
            String instanceKey,
            String fileName
    ) {
        assertEquals(1, invalid.size());
        assertInvalid(invalid.get(0), instanceKey, fileName);
    }

    private static void assertInvalid(
            Decision decision,
            String instanceKey,
            String fileName
    ) {
        assertEquals(instanceKey, decision.legacyInstanceKey());
        assertEquals(fileName, decision.legacyFileName());
        assertEquals(Outcome.UNRESOLVED_INVALID_NAME, decision.outcome());
        assertTrue(decision.target().isEmpty());
    }
}
