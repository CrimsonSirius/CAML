package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Decision;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.MigrationPlan;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Outcome;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.PlanStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateMigrationMergerTest {
    @TempDir
    Path temp;

    @Test
    void t01AndT02EmptyPlanPreservesCurrentSnapshotReference() {
        ModStateSnapshot empty = ModStateSnapshot.empty();
        ModStateMigrationMerger.MergeResult emptyResult = ModStateMigrationMerger.merge(
                empty, ready());

        assertSame(empty, emptyResult.snapshot());
        assertTrue(emptyResult.addedKeys().isEmpty());
        assertTrue(emptyResult.deferred().isEmpty());
        assertFalse(emptyResult.hasDeferred());

        ModStateSnapshot existing = snapshot(
                key("t02/mods", "keep.jar"), ModEnabledState.ENABLED);
        ModStateMigrationMerger.MergeResult existingResult =
                ModStateMigrationMerger.merge(existing, ready());

        assertSame(existing, existingResult.snapshot());
        assertTrue(existingResult.addedKeys().isEmpty());
        assertTrue(existingResult.deferred().isEmpty());
        assertFalse(existingResult.hasDeferred());
    }

    @Test
    void t03CandidateDisabledFileAddsDisabledState() {
        ModStateKey target = key("t03/mods", "old.jar");
        Decision decision = candidate(
                "legacy-a", Outcome.CANDIDATE_DISABLED_FILE, target);

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                ModStateSnapshot.empty(), ready(decision));

        assertEquals(Set.of(target), result.addedKeys());
        assertTrue(result.deferred().isEmpty());
        assertFalse(result.hasDeferred());
        assertEquals(1, result.snapshot().size());
        assertEquals(Optional.of(ModEnabledState.DISABLED), result.snapshot().find(target));
    }

    @Test
    void t04CandidateEnabledFileIsDeferredWithoutChangingSnapshot() {
        ModStateSnapshot current = snapshot(
                key("t04/mods", "keep.jar"), ModEnabledState.ENABLED);
        ModStateKey target = key("t04/mods", "old.jar");
        Decision decision = candidate(
                "legacy-a", Outcome.CANDIDATE_ENABLED_FILE, target);

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                current, ready(decision));

        assertSame(current, result.snapshot());
        assertTrue(result.addedKeys().isEmpty());
        assertEquals(List.of(decision), result.deferred());
        assertTrue(result.hasDeferred());
        assertTrue(result.snapshot().find(target).isEmpty());
    }

    @Test
    void t05AndT06KeepExplicitStatesAreValidatedAndPreserved() {
        ModStateKey enabledKey = key("t05/mods", "enabled.jar");
        ModStateKey disabledKey = key("t06/mods", "disabled.jar");
        ModStateSnapshot current = ModStateSnapshot.empty()
                .with(enabledKey, ModEnabledState.ENABLED)
                .with(disabledKey, ModEnabledState.DISABLED);
        Decision enabledDecision = candidate(
                "legacy-enabled", Outcome.KEEP_EXPLICIT_ENABLED, enabledKey);
        Decision disabledDecision = candidate(
                "legacy-disabled", Outcome.KEEP_EXPLICIT_DISABLED, disabledKey);

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                current, ready(enabledDecision, disabledDecision));

        assertSame(current, result.snapshot());
        assertTrue(result.addedKeys().isEmpty());
        assertTrue(result.deferred().isEmpty());
        assertFalse(result.hasDeferred());
    }

    @Test
    void t07ToT12UnresolvedOutcomesAreDeferred() {
        List<Outcome> unresolvedOutcomes = List.of(
                Outcome.UNRESOLVED_UNKNOWN_INSTANCE,
                Outcome.UNRESOLVED_INVALID_NAME,
                Outcome.UNRESOLVED_MISSING,
                Outcome.UNRESOLVED_AMBIGUOUS,
                Outcome.UNRESOLVED_CONFLICT,
                Outcome.UNRESOLVED_UNAVAILABLE);
        List<Decision> decisions = new ArrayList<>();
        for (int index = 0; index < unresolvedOutcomes.size(); index++) {
            decisions.add(unresolved(
                    "legacy-" + index,
                    "old-" + index + ".jar",
                    unresolvedOutcomes.get(index)));
        }

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                ModStateSnapshot.empty(),
                new MigrationPlan(PlanStatus.READY, decisions));

        assertTrue(result.addedKeys().isEmpty());
        assertEquals(decisions, result.deferred());
        assertTrue(result.hasDeferred());
        assertTrue(result.snapshot().isEmpty());
    }

    @Test
    void t13SameTargetFromTwoHistoricalInstancesIsAddedOnce() {
        ModStateKey target = key("t13/mods", "old.jar");
        Decision first = candidate(
                "legacy-a", Outcome.CANDIDATE_DISABLED_FILE, target);
        Decision second = candidate(
                "legacy-b", Outcome.CANDIDATE_DISABLED_FILE, target);

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                ModStateSnapshot.empty(), ready(first, second));

        assertEquals(Set.of(target), result.addedKeys());
        assertEquals(1, result.addedKeys().size());
        assertEquals(1, result.snapshot().size());
        assertEquals(Optional.of(ModEnabledState.DISABLED), result.snapshot().find(target));
        assertTrue(result.deferred().isEmpty());
    }

    @Test
    void t14DifferentDirectoriesWithSameNameAreAddedSeparately() {
        ModStateKey first = key("t14/one/mods", "old.jar");
        ModStateKey second = key("t14/two/mods", "old.jar");
        MigrationPlan plan = ready(
                candidate("legacy-a", Outcome.CANDIDATE_DISABLED_FILE, first),
                candidate("legacy-b", Outcome.CANDIDATE_DISABLED_FILE, second));

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                ModStateSnapshot.empty(), plan);

        assertEquals(Set.of(first, second), result.addedKeys());
        assertEquals(2, result.snapshot().size());
        assertEquals(Optional.of(ModEnabledState.DISABLED), result.snapshot().find(first));
        assertEquals(Optional.of(ModEnabledState.DISABLED), result.snapshot().find(second));
    }

    @Test
    void t15EquivalentNormalizedDirectoriesMergeToOneTarget() {
        Path directory = temp.resolve("t15/mods");
        ModStateKey direct = ModStateKey.of(directory, "old.jar");
        ModStateKey equivalent = ModStateKey.of(
                directory.resolve("nested/..").normalize(), "old.jar");
        assertEquals(direct, equivalent);
        MigrationPlan plan = ready(
                candidate("legacy-a", Outcome.CANDIDATE_DISABLED_FILE, direct),
                candidate("legacy-b", Outcome.CANDIDATE_DISABLED_FILE, equivalent));

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                ModStateSnapshot.empty(), plan);

        assertEquals(Set.of(direct), result.addedKeys());
        assertEquals(1, result.snapshot().size());
    }

    @Test
    void t16ExistingUnrelatedStatesArePreserved() {
        ModStateKey enabledKey = key("t16/mods", "enabled.jar");
        ModStateKey disabledKey = key("t16/mods", "disabled.jar");
        ModStateKey addedKey = key("t16/mods", "added.jar");
        ModStateSnapshot current = ModStateSnapshot.empty()
                .with(enabledKey, ModEnabledState.ENABLED)
                .with(disabledKey, ModEnabledState.DISABLED);
        MigrationPlan plan = ready(candidate(
                "legacy-a", Outcome.CANDIDATE_DISABLED_FILE, addedKey));

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                current, plan);

        assertEquals(3, result.snapshot().size());
        assertEquals(Optional.of(ModEnabledState.ENABLED), result.snapshot().find(enabledKey));
        assertEquals(Optional.of(ModEnabledState.DISABLED), result.snapshot().find(disabledKey));
        assertEquals(Optional.of(ModEnabledState.DISABLED), result.snapshot().find(addedKey));
        assertEquals(Set.of(addedKey), result.addedKeys());
    }

    @Test
    void t17SafeAdditionAndDeferredDecisionsAreMixed() {
        ModStateKey added = key("t17/mods", "safe.jar");
        ModStateKey enabled = key("t17/mods", "enabled.jar");
        Decision addDecision = candidate(
                "legacy-safe", Outcome.CANDIDATE_DISABLED_FILE, added);
        Decision enabledDecision = candidate(
                "legacy-enabled", Outcome.CANDIDATE_ENABLED_FILE, enabled);
        Decision missingDecision = unresolved(
                "legacy-missing", "missing.jar", Outcome.UNRESOLVED_MISSING);

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                ModStateSnapshot.empty(), ready(addDecision, enabledDecision, missingDecision));

        assertEquals(Set.of(added), result.addedKeys());
        assertEquals(List.of(enabledDecision, missingDecision), result.deferred());
        assertEquals(1, result.snapshot().size());
        assertEquals(Optional.of(ModEnabledState.DISABLED), result.snapshot().find(added));
    }

    @Test
    void t18SafeAdditionKeepAndDeferredAreMixed() {
        ModStateKey keep = key("t18/mods", "keep.jar");
        ModStateKey added = key("t18/mods", "added.jar");
        ModStateSnapshot current = snapshot(keep, ModEnabledState.ENABLED);
        Decision keepDecision = candidate(
                "legacy-keep", Outcome.KEEP_EXPLICIT_ENABLED, keep);
        Decision addDecision = candidate(
                "legacy-add", Outcome.CANDIDATE_DISABLED_FILE, added);
        Decision unavailableDecision = unresolved(
                "legacy-unavailable", "unavailable.jar", Outcome.UNRESOLVED_UNAVAILABLE);

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                current, ready(keepDecision, addDecision, unavailableDecision));

        assertEquals(Set.of(added), result.addedKeys());
        assertEquals(List.of(unavailableDecision), result.deferred());
        assertEquals(2, result.snapshot().size());
        assertEquals(Optional.of(ModEnabledState.ENABLED), result.snapshot().find(keep));
        assertEquals(Optional.of(ModEnabledState.DISABLED), result.snapshot().find(added));
    }

    @Test
    void t19DeferredKeepsAllHistoricalDecisionsWithoutDeduplicatingByTarget() {
        ModStateKey sharedTarget = key("t19/mods", "shared.jar");
        List<Decision> decisions = List.of(
                candidate("legacy-a", Outcome.CANDIDATE_ENABLED_FILE, sharedTarget),
                candidate("legacy-b", Outcome.CANDIDATE_ENABLED_FILE, sharedTarget),
                unresolved("legacy-c", "missing.jar", Outcome.UNRESOLVED_MISSING),
                unresolved("legacy-d", "missing.jar", Outcome.UNRESOLVED_MISSING));

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                ModStateSnapshot.empty(),
                new MigrationPlan(PlanStatus.READY, decisions));

        assertEquals(4, result.deferred().size());
        for (int index = 0; index < decisions.size(); index++) {
            assertSame(decisions.get(index), result.deferred().get(index));
        }
        assertTrue(result.addedKeys().isEmpty());
    }

    @Test
    void t20BlockedPlansAreRejected() {
        for (PlanStatus status : List.of(
                PlanStatus.BLOCKED_LEGACY_PARTIAL,
                PlanStatus.BLOCKED_LEGACY_INVALID,
                PlanStatus.BLOCKED_CURRENT_INVALID,
                PlanStatus.BLOCKED_CURRENT_UNSUPPORTED,
                PlanStatus.BLOCKED_HISTORY_INVALID,
                PlanStatus.BLOCKED_HISTORY_UNSUPPORTED)) {
            MigrationPlan plan = new MigrationPlan(status, List.of());
            IllegalArgumentException failure = assertThrows(
                    IllegalArgumentException.class,
                    () -> ModStateMigrationMerger.merge(ModStateSnapshot.empty(), plan));
            assertTrue(failure.getMessage().contains("BLOCKED"));
        }
    }

    @Test
    void t21ToT23KeepExplicitValidationRejectsMismatchAndMissingTarget() {
        ModStateKey target = key("t21/mods", "old.jar");
        Decision keepEnabled = candidate(
                "legacy-a", Outcome.KEEP_EXPLICIT_ENABLED, target);
        Decision keepDisabled = candidate(
                "legacy-b", Outcome.KEEP_EXPLICIT_DISABLED, target);

        assertThrows(IllegalArgumentException.class,
                () -> ModStateMigrationMerger.merge(
                        snapshot(target, ModEnabledState.DISABLED),
                        ready(keepEnabled)));
        assertThrows(IllegalArgumentException.class,
                () -> ModStateMigrationMerger.merge(
                        snapshot(target, ModEnabledState.ENABLED),
                        ready(keepDisabled)));
        assertThrows(IllegalArgumentException.class,
                () -> ModStateMigrationMerger.merge(
                        ModStateSnapshot.empty(), ready(keepEnabled)));
        assertThrows(IllegalArgumentException.class,
                () -> ModStateMigrationMerger.merge(
                        ModStateSnapshot.empty(), ready(keepDisabled)));
    }

    @Test
    void t24CandidateTargetAlreadyPresentInCurrentIsRejected() {
        ModStateKey target = key("t24/mods", "old.jar");
        ModStateSnapshot current = snapshot(target, ModEnabledState.ENABLED);

        for (Outcome outcome : List.of(
                Outcome.CANDIDATE_DISABLED_FILE,
                Outcome.CANDIDATE_ENABLED_FILE)) {
            Decision decision = candidate("legacy-a", outcome, target);
            assertThrows(IllegalArgumentException.class,
                    () -> ModStateMigrationMerger.merge(current, ready(decision)));
        }
    }

    @Test
    void t25AndT26OppositeCandidatesAreRejectedInAnyOrder() {
        ModStateKey target = key("t25/mods", "old.jar");
        Decision enabledDecision = candidate(
                "legacy-enabled", Outcome.CANDIDATE_ENABLED_FILE, target);
        Decision disabledDecision = candidate(
                "legacy-disabled", Outcome.CANDIDATE_DISABLED_FILE, target);

        assertThrows(IllegalArgumentException.class,
                () -> ModStateMigrationMerger.merge(
                        ModStateSnapshot.empty(), ready(disabledDecision, enabledDecision)));
        assertThrows(IllegalArgumentException.class,
                () -> ModStateMigrationMerger.merge(
                        ModStateSnapshot.empty(), ready(enabledDecision, disabledDecision)));
    }

    @Test
    void t27NullParametersAndCollectionElementsAreRejected() {
        ModStateSnapshot current = ModStateSnapshot.empty();
        MigrationPlan plan = ready();

        assertThrows(NullPointerException.class,
                () -> ModStateMigrationMerger.merge(null, plan));
        assertThrows(NullPointerException.class,
                () -> ModStateMigrationMerger.merge(current, null));
        assertThrows(NullPointerException.class,
                () -> new ModStateMigrationMerger.MergeResult(null, Set.of(), List.of()));
        assertThrows(NullPointerException.class,
                () -> new ModStateMigrationMerger.MergeResult(current, null, List.of()));
        assertThrows(NullPointerException.class,
                () -> new ModStateMigrationMerger.MergeResult(current, Set.of(), null));

        Set<ModStateKey> addedWithNull = new LinkedHashSet<>();
        addedWithNull.add(null);
        assertThrows(NullPointerException.class,
                () -> new ModStateMigrationMerger.MergeResult(
                        current, addedWithNull, List.of()));

        List<Decision> deferredWithNull = new ArrayList<>();
        deferredWithNull.add(null);
        assertThrows(NullPointerException.class,
                () -> new ModStateMigrationMerger.MergeResult(
                        current, Set.of(), deferredWithNull));
    }

    @Test
    void t28MergeResultDefensivelyCopiesAndExposesUnmodifiableCollections() {
        ModStateSnapshot current = ModStateSnapshot.empty();
        ModStateKey added = key("t28/mods", "a.jar");
        Decision deferredDecision = unresolved(
                "legacy-a", "missing.jar", Outcome.UNRESOLVED_MISSING);
        Set<ModStateKey> inputAdded = new LinkedHashSet<>();
        inputAdded.add(added);
        List<Decision> inputDeferred = new ArrayList<>();
        inputDeferred.add(deferredDecision);

        ModStateMigrationMerger.MergeResult result =
                new ModStateMigrationMerger.MergeResult(
                        current, inputAdded, inputDeferred);
        inputAdded.add(key("t28/mods", "b.jar"));
        inputDeferred.clear();

        assertEquals(Set.of(added), result.addedKeys());
        assertEquals(List.of(deferredDecision), result.deferred());
        assertTrue(result.hasDeferred());
        assertThrows(UnsupportedOperationException.class,
                () -> result.addedKeys().add(key("t28/mods", "c.jar")));
        assertThrows(UnsupportedOperationException.class,
                () -> result.deferred().add(deferredDecision));
    }

    @Test
    void t29NoAdditionsReusesCurrentSnapshotReference() {
        ModStateSnapshot current = snapshot(
                key("t29/mods", "keep.jar"), ModEnabledState.DISABLED);
        ModStateKey target = key("t29/mods", "enabled.jar");
        MigrationPlan plan = ready(candidate(
                "legacy-a", Outcome.CANDIDATE_ENABLED_FILE, target));

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                current, plan);

        assertSame(current, result.snapshot());
        assertTrue(result.addedKeys().isEmpty());
        assertEquals(1, result.deferred().size());
    }

    @Test
    void t30DecisionOrderDoesNotChangeFinalSnapshotContent() {
        ModStateKey first = key("t30/one/mods", "a.jar");
        ModStateKey second = key("t30/two/mods", "b.jar");
        Decision firstDecision = candidate(
                "legacy-a", Outcome.CANDIDATE_DISABLED_FILE, first);
        Decision secondDecision = candidate(
                "legacy-b", Outcome.CANDIDATE_DISABLED_FILE, second);

        ModStateMigrationMerger.MergeResult forward = ModStateMigrationMerger.merge(
                ModStateSnapshot.empty(), ready(firstDecision, secondDecision));
        ModStateMigrationMerger.MergeResult reversed = ModStateMigrationMerger.merge(
                ModStateSnapshot.empty(), ready(secondDecision, firstDecision));

        assertEquals(forward.snapshot(), reversed.snapshot());
        assertEquals(forward.addedKeys(), reversed.addedKeys());
        assertEquals(2, forward.snapshot().size());
    }

    @Test
    void t31LargeIndependentCandidateSetMergesInOnePass() {
        int count = 5000;
        List<Decision> decisions = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            ModStateKey target = key("t31/mods", "mod-" + index + ".jar");
            decisions.add(candidate(
                    "legacy-" + index,
                    Outcome.CANDIDATE_DISABLED_FILE,
                    target));
        }
        MigrationPlan plan = new MigrationPlan(PlanStatus.READY, decisions);

        ModStateMigrationMerger.MergeResult result = ModStateMigrationMerger.merge(
                ModStateSnapshot.empty(), plan);

        assertEquals(count, result.addedKeys().size());
        assertEquals(count, result.snapshot().size());
        assertTrue(result.deferred().isEmpty());
        for (ModStateKey target : result.addedKeys()) {
            assertEquals(Optional.of(ModEnabledState.DISABLED),
                    result.snapshot().find(target));
        }
    }

    @Test
    void t32RepeatedMergeDoesNotMutateCurrentOrPlan() {
        ModStateKey existing = key("t32/mods", "keep.jar");
        ModStateKey added = key("t32/mods", "added.jar");
        ModStateKey deferredTarget = key("t32/mods", "enabled.jar");
        ModStateSnapshot current = snapshot(existing, ModEnabledState.ENABLED);
        Decision addDecision = candidate(
                "legacy-add", Outcome.CANDIDATE_DISABLED_FILE, added);
        Decision deferredDecision = candidate(
                "legacy-enabled", Outcome.CANDIDATE_ENABLED_FILE, deferredTarget);
        Decision unresolvedDecision = unresolved(
                "legacy-missing", "missing.jar", Outcome.UNRESOLVED_MISSING);
        List<Decision> decisions = List.of(
                addDecision, deferredDecision, unresolvedDecision);
        MigrationPlan plan = new MigrationPlan(PlanStatus.READY, decisions);
        Map<ModStateKey, ModEnabledState> currentBefore = current.states();

        ModStateMigrationMerger.MergeResult first =
                ModStateMigrationMerger.merge(current, plan);
        ModStateMigrationMerger.MergeResult second =
                ModStateMigrationMerger.merge(current, plan);

        assertEquals(currentBefore, current.states());
        assertEquals(decisions, plan.decisions());
        assertSame(addDecision, plan.decisions().get(0));
        assertSame(deferredDecision, plan.decisions().get(1));
        assertSame(unresolvedDecision, plan.decisions().get(2));
        assertEquals(first.snapshot(), second.snapshot());
        assertEquals(first.addedKeys(), second.addedKeys());
        assertEquals(first.deferred(), second.deferred());
        assertEquals(2, first.deferred().size());
        assertSame(deferredDecision, first.deferred().get(0));
        assertSame(unresolvedDecision, first.deferred().get(1));
        assertInstanceOf(ModStateSnapshot.class, first.snapshot());
    }

    private ModStateKey key(String relativeDirectory, String fileName) {
        return ModStateKey.of(
                temp.resolve(relativeDirectory).toAbsolutePath().normalize(),
                fileName);
    }

    private static ModStateSnapshot snapshot(
            ModStateKey key,
            ModEnabledState state
    ) {
        return ModStateSnapshot.empty().with(key, state);
    }

    private static Decision candidate(
            String legacyInstanceKey,
            Outcome outcome,
            ModStateKey target
    ) {
        return new Decision(
                legacyInstanceKey,
                target.baseFileName(),
                outcome,
                Optional.of(target));
    }

    private static Decision unresolved(
            String legacyInstanceKey,
            String legacyFileName,
            Outcome outcome
    ) {
        return new Decision(
                legacyInstanceKey,
                legacyFileName,
                outcome,
                Optional.empty());
    }

    private static MigrationPlan ready(Decision... decisions) {
        return new MigrationPlan(PlanStatus.READY, List.of(decisions));
    }
}
