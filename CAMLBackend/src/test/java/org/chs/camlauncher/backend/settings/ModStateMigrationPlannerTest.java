package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.CandidateDirectories;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Decision;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.DiskState;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.MigrationPlan;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Outcome;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.PlanStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateMigrationPlannerTest {
    @TempDir
    Path temp;

    @Test
    void t01AbsentLegacyAndCurrentProduceReadyEmptyPlan() {
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyAbsent(), currentAbsent(), Map.of(), Map.of());

        assertReadyEmpty(plan);
    }

    @Test
    void t02EmptyValidLegacyAndCurrentProduceReadyEmptyPlan() {
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(Map.of()),
                currentValid(ModStateSnapshot.empty()),
                Map.of(),
                Map.of());

        assertReadyEmpty(plan);
    }

    @Test
    void t03InvalidLegacyBlocksMigration() {
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyInvalid(),
                currentAbsent(),
                Map.of("instance-a", candidateDirectories("t03")),
                observations(
                        dir("t03/shared-mods"),
                        dir("t03/isolated-mods"),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING));

        assertBlocked(plan, PlanStatus.BLOCKED_LEGACY_INVALID);
    }

    @Test
    void t04PartialLegacyBlocksAllCandidates() {
        CandidateDirectories candidates = candidateDirectories("t04");
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyPartial(Map.of("instance-a", List.of("old.jar"))),
                currentAbsent(),
                Map.of("instance-a", candidates),
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING));

        assertBlocked(plan, PlanStatus.BLOCKED_LEGACY_PARTIAL);
    }

    @Test
    void t05InvalidCurrentBlocksMigration() {
        CandidateDirectories candidates = candidateDirectories("t05");
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(Map.of("instance-a", List.of("old.jar"))),
                currentInvalid(),
                Map.of("instance-a", candidates),
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING));

        assertBlocked(plan, PlanStatus.BLOCKED_CURRENT_INVALID);
    }

    @Test
    void t06UnsupportedCurrentBlocksMigration() {
        CandidateDirectories candidates = candidateDirectories("t06");
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(Map.of("instance-a", List.of("old.jar"))),
                currentUnsupported(),
                Map.of("instance-a", candidates),
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING));

        assertBlocked(plan, PlanStatus.BLOCKED_CURRENT_UNSUPPORTED);
    }

    @Test
    void t07CurrentInvalidTakesPriorityOverLegacyInvalid() {
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyInvalid(), currentInvalid(), Map.of(), Map.of());

        assertBlocked(plan, PlanStatus.BLOCKED_CURRENT_INVALID);
    }

    @Test
    void t08CurrentUnsupportedTakesPriorityOverLegacyPartial() {
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyPartial(Map.of("instance-a", List.of("old.jar"))),
                currentUnsupported(),
                Map.of(),
                Map.of());

        assertBlocked(plan, PlanStatus.BLOCKED_CURRENT_UNSUPPORTED);
    }

    @Test
    void t09ExactLegacyInstanceKeyMatches() {
        CandidateDirectories candidates = candidateDirectories("t09");
        MigrationPlan plan = planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING));

        Decision decision = onlyDecision(plan);

        assertEquals("instance-a", decision.legacyInstanceKey());
        assertEquals("old.jar", decision.legacyFileName());
        assertCandidate(
                decision,
                Outcome.CANDIDATE_ENABLED_FILE,
                candidates.sharedModsDirectory(),
                "old.jar");
    }

    @Test
    void t10UnknownLegacyKeyIsUnresolved() {
        CandidateDirectories candidates = candidateDirectories("t10");
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(Map.of("unknown-key", List.of("old.jar"))),
                currentAbsent(),
                Map.of("known-key", candidates),
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING));

        Decision decision = onlyDecision(plan);

        assertEquals("unknown-key", decision.legacyInstanceKey());
        assertEquals("old.jar", decision.legacyFileName());
        assertUnresolved(decision, Outcome.UNRESOLVED_UNKNOWN_INSTANCE);
    }

    @Test
    void t11MalformedLegacyKeyDoesNotCrash() {
        LegacyModStateCodec.Decoded legacy =
                LegacyModStateCodec.decode("{\"not-base64-%%%\":[\"old.jar\"]}");
        assertEquals(LegacyModStateCodec.Status.VALID, legacy.status());

        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacy,
                currentAbsent(),
                Map.of("other-key", candidateDirectories("t11")),
                Map.of());

        Decision decision = onlyDecision(plan);
        assertEquals("not-base64-%%%", decision.legacyInstanceKey());
        assertUnresolved(decision, Outcome.UNRESOLVED_UNKNOWN_INSTANCE);
    }

    @Test
    void t12DifferentGameRootsDoNotMatch() {
        Path gameA = dir("t12/game-a");
        Path gameB = dir("t12/game-b");
        String keyA = SettingsCodec.instanceKey(gameA, "A");
        String keyB = SettingsCodec.instanceKey(gameB, "A");
        assertNotEquals(keyA, keyB);

        CandidateDirectories candidatesB = candidateDirectories("t12-b");
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(Map.of(keyA, List.of("old.jar"))),
                currentAbsent(),
                Map.of(keyB, candidatesB),
                observations(
                        candidatesB.sharedModsDirectory(),
                        candidatesB.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING));

        Decision decision = onlyDecision(plan);
        assertEquals(keyA, decision.legacyInstanceKey());
        assertUnresolved(decision, Outcome.UNRESOLVED_UNKNOWN_INSTANCE);
    }

    @Test
    void t13WhitespaceOrPrefixSuffixLegacyKeyNotRepaired() {
        CandidateDirectories candidates = candidateDirectories("t13");
        Map<ModStateKey, DiskState> observations = observations(
                candidates.sharedModsDirectory(),
                candidates.isolatedModsDirectory(),
                "old.jar",
                DiskState.ENABLED_FILE,
                DiskState.MISSING);
        Map<String, CandidateDirectories> known = Map.of("instance-a", candidates);

        for (String variant : List.of(
                " instance-a", "instance-a ", "xinstance-a", "instance-ay")) {
            MigrationPlan plan = ModStateMigrationPlanner.plan(
                    legacyStates(Map.of(variant, List.of("old.jar"))),
                    currentAbsent(),
                    known,
                    observations);
            Decision decision = onlyDecision(plan);
            assertEquals(variant, decision.legacyInstanceKey());
            assertUnresolved(decision, Outcome.UNRESOLVED_UNKNOWN_INSTANCE);
        }
    }

    @Test
    void t14InvalidFileNamesAreUnresolved() {
        CandidateDirectories candidates = candidateDirectories("t14");
        List<String> invalidNames = List.of(
                "",
                "   ",
                ".",
                "..",
                "../old.jar",
                "sub/old.jar",
                "sub\\old.jar",
                "/tmp/old.jar",
                "old.zip",
                "old.jar.disabled",
                "old.jar.DISABLED",
                " old.jar",
                "old.jar ",
                "bad\0.jar",
                "\0old.jar",
                "old.jar\0",
                "old.jar.disabled.disabled");

        for (String name : invalidNames) {
            MigrationPlan plan = planSingle(
                    "instance-a", name, currentAbsent(), candidates, Map.of());
            Decision decision = onlyDecision(plan);
            assertEquals(Outcome.UNRESOLVED_INVALID_NAME, decision.outcome(), label(name));
            assertEquals("instance-a", decision.legacyInstanceKey(), label(name));
            assertEquals(name, decision.legacyFileName(), label(name));
            assertTrue(decision.target().isEmpty(), label(name));
            assertTrue(decision.isUnresolved(), label(name));
        }
    }

    @Test
    void t15DisabledSuffixesAreNotAutoNormalized() {
        CandidateDirectories candidates = candidateDirectories("t15");
        Map<ModStateKey, DiskState> observations = observations(
                candidates.sharedModsDirectory(),
                candidates.isolatedModsDirectory(),
                "old.jar",
                DiskState.ENABLED_FILE,
                DiskState.MISSING);

        for (String name : List.of(
                "old.jar.disabled", "old.jar.DISABLED", "old.jar.DiSaBlEd")) {
            Decision decision = onlyDecision(planSingle(
                    "instance-a", name, currentAbsent(), candidates, observations));
            assertUnresolved(decision, Outcome.UNRESOLVED_INVALID_NAME);
            assertTrue(decision.target().isEmpty());
        }
    }

    @Test
    void t16WhitespaceAndNulNamesKeepRawDiagnostics() {
        CandidateDirectories candidates = candidateDirectories("t16");
        List<String> names = List.of(
                " old.jar ",
                "\told.jar",
                "old.jar\n",
                "\0old.jar",
                "old.jar\0",
                " \0old.jar ");

        for (String name : names) {
            Decision decision = onlyDecision(planSingle(
                    "instance-a", name, currentAbsent(), candidates, Map.of()));
            assertUnresolved(decision, Outcome.UNRESOLVED_INVALID_NAME);
            assertEquals(name, decision.legacyFileName(), label(name));
        }
    }

    @Test
    void t17FileNameCaseIsNotMerged() {
        Path shared = dir("t17/shared-mods");
        Path isolated = dir("t17/isolated-mods");
        CandidateDirectories candidates = new CandidateDirectories(shared, isolated);
        Map<ModStateKey, DiskState> observations = new LinkedHashMap<>();
        putPairObservation(
                observations, shared, isolated, "Example.jar",
                DiskState.ENABLED_FILE, DiskState.MISSING);
        putPairObservation(
                observations, shared, isolated, "example.jar",
                DiskState.ENABLED_FILE, DiskState.MISSING);

        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(Map.of(
                        "instance-a", List.of("example.jar", "Example.jar"))),
                currentAbsent(),
                Map.of("instance-a", candidates),
                observations);

        assertEquals(2, plan.decisions().size());
        assertEquals("Example.jar", plan.decisions().get(0).legacyFileName());
        assertEquals("example.jar", plan.decisions().get(1).legacyFileName());
        assertNotEquals(
                plan.decisions().get(0).target(),
                plan.decisions().get(1).target());
    }

    @Test
    void t18BothCandidatesMissingIsUnresolvedMissing() {
        Decision decision = onlyDecision(
                planPair("t18", DiskState.MISSING, DiskState.MISSING));

        assertUnresolved(decision, Outcome.UNRESOLVED_MISSING);
    }

    @Test
    void t19SharedEnabledFileIsCandidate() {
        CandidateDirectories candidates = candidateDirectories("t19");
        Decision decision = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING)));

        assertCandidate(
                decision,
                Outcome.CANDIDATE_ENABLED_FILE,
                candidates.sharedModsDirectory(),
                "old.jar");
    }

    @Test
    void t20SharedDisabledFileIsCandidate() {
        CandidateDirectories candidates = candidateDirectories("t20");
        Decision decision = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.DISABLED_FILE,
                        DiskState.MISSING)));

        assertCandidate(
                decision,
                Outcome.CANDIDATE_DISABLED_FILE,
                candidates.sharedModsDirectory(),
                "old.jar");
    }

    @Test
    void t21IsolatedEnabledFileIsCandidate() {
        CandidateDirectories candidates = candidateDirectories("t21");
        Decision decision = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.MISSING,
                        DiskState.ENABLED_FILE)));

        assertCandidate(
                decision,
                Outcome.CANDIDATE_ENABLED_FILE,
                candidates.isolatedModsDirectory(),
                "old.jar");
    }

    @Test
    void t22IsolatedDisabledFileIsCandidate() {
        CandidateDirectories candidates = candidateDirectories("t22");
        Decision decision = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.MISSING,
                        DiskState.DISABLED_FILE)));

        assertCandidate(
                decision,
                Outcome.CANDIDATE_DISABLED_FILE,
                candidates.isolatedModsDirectory(),
                "old.jar");
    }

    @Test
    void t23TwoEnabledFilesAreAmbiguous() {
        Decision decision = onlyDecision(
                planPair("t23", DiskState.ENABLED_FILE, DiskState.ENABLED_FILE));

        assertUnresolved(decision, Outcome.UNRESOLVED_AMBIGUOUS);
    }

    @Test
    void t24TwoDisabledFilesAreAmbiguous() {
        Decision decision = onlyDecision(
                planPair("t24", DiskState.DISABLED_FILE, DiskState.DISABLED_FILE));

        assertUnresolved(decision, Outcome.UNRESOLVED_AMBIGUOUS);
    }

    @Test
    void t25MixedEnabledAndDisabledFilesAreAmbiguous() {
        Decision first = onlyDecision(
                planPair("t25-a", DiskState.ENABLED_FILE, DiskState.DISABLED_FILE));
        Decision second = onlyDecision(
                planPair("t25-b", DiskState.DISABLED_FILE, DiskState.ENABLED_FILE));

        assertUnresolved(first, Outcome.UNRESOLVED_AMBIGUOUS);
        assertUnresolved(second, Outcome.UNRESOLVED_AMBIGUOUS);
    }

    @Test
    void t26ConflictInAnyCandidateIsUnresolvedConflict() {
        Decision sharedConflict = onlyDecision(
                planPair("t26-a", DiskState.CONFLICT, DiskState.MISSING));
        Decision isolatedConflict = onlyDecision(
                planPair("t26-b", DiskState.MISSING, DiskState.CONFLICT));

        assertUnresolved(sharedConflict, Outcome.UNRESOLVED_CONFLICT);
        assertUnresolved(isolatedConflict, Outcome.UNRESOLVED_CONFLICT);
    }

    @Test
    void t27UnavailableCandidateIsUnresolvedUnavailable() {
        Decision sharedUnavailable = onlyDecision(
                planPair("t27-a", DiskState.UNAVAILABLE, DiskState.ENABLED_FILE));
        Decision isolatedUnavailable = onlyDecision(
                planPair("t27-b", DiskState.ENABLED_FILE, DiskState.UNAVAILABLE));

        assertUnresolved(sharedUnavailable, Outcome.UNRESOLVED_UNAVAILABLE);
        assertUnresolved(isolatedUnavailable, Outcome.UNRESOLVED_UNAVAILABLE);
    }

    @Test
    void t28ConflictTakesPriorityOverUnavailable() {
        Decision first = onlyDecision(
                planPair("t28-a", DiskState.CONFLICT, DiskState.UNAVAILABLE));
        Decision second = onlyDecision(
                planPair("t28-b", DiskState.UNAVAILABLE, DiskState.CONFLICT));

        assertUnresolved(first, Outcome.UNRESOLVED_CONFLICT);
        assertUnresolved(second, Outcome.UNRESOLVED_CONFLICT);
    }

    @Test
    void t29MissingObservationForOneDirectoryIsUnavailable() {
        CandidateDirectories candidates = candidateDirectories("t29");
        Map<ModStateKey, DiskState> observations = Map.of(
                ModStateKey.of(candidates.sharedModsDirectory(), "old.jar"),
                DiskState.ENABLED_FILE);

        Decision decision = onlyDecision(planSingle(
                "instance-a", "old.jar", currentAbsent(), candidates, observations));

        assertUnresolved(decision, Outcome.UNRESOLVED_UNAVAILABLE);
    }

    @Test
    void t30EmptyObservationsIsUnavailable() {
        Decision decision = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidateDirectories("t30"),
                Map.of()));

        assertUnresolved(decision, Outcome.UNRESOLVED_UNAVAILABLE);
    }

    @Test
    void t31ExplicitEnabledIsKept() {
        CandidateDirectories candidates = candidateDirectories("t31");
        ModStateKey target = ModStateKey.of(
                candidates.sharedModsDirectory(), "old.jar");
        MigrationPlan plan = planSingle(
                "instance-a",
                "old.jar",
                currentValid(ModStateSnapshot.empty()
                        .with(target, ModEnabledState.ENABLED)),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING));

        assertKeepExplicit(
                onlyDecision(plan), Outcome.KEEP_EXPLICIT_ENABLED, target);
    }

    @Test
    void t32ExplicitDisabledIsKept() {
        CandidateDirectories candidates = candidateDirectories("t32");
        ModStateKey target = ModStateKey.of(
                candidates.sharedModsDirectory(), "old.jar");
        MigrationPlan plan = planSingle(
                "instance-a",
                "old.jar",
                currentValid(ModStateSnapshot.empty()
                        .with(target, ModEnabledState.DISABLED)),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.DISABLED_FILE,
                        DiskState.MISSING));

        assertKeepExplicit(
                onlyDecision(plan), Outcome.KEEP_EXPLICIT_DISABLED, target);
    }

    @Test
    void t33ExplicitEnabledSurvivesDisabledDiskFile() {
        CandidateDirectories candidates = candidateDirectories("t33");
        ModStateKey target = ModStateKey.of(
                candidates.sharedModsDirectory(), "old.jar");
        MigrationPlan plan = planSingle(
                "instance-a",
                "old.jar",
                currentValid(ModStateSnapshot.empty()
                        .with(target, ModEnabledState.ENABLED)),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.DISABLED_FILE,
                        DiskState.MISSING));

        assertKeepExplicit(
                onlyDecision(plan), Outcome.KEEP_EXPLICIT_ENABLED, target);
    }

    @Test
    void t34ExplicitDisabledSurvivesEnabledDiskFile() {
        CandidateDirectories candidates = candidateDirectories("t34");
        ModStateKey target = ModStateKey.of(
                candidates.sharedModsDirectory(), "old.jar");
        MigrationPlan plan = planSingle(
                "instance-a",
                "old.jar",
                currentValid(ModStateSnapshot.empty()
                        .with(target, ModEnabledState.DISABLED)),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING));

        assertKeepExplicit(
                onlyDecision(plan), Outcome.KEEP_EXPLICIT_DISABLED, target);
    }

    @Test
    void t35OtherDirectoryExplicitStateDoesNotAffectTarget() {
        CandidateDirectories candidates = candidateDirectories("t35");
        ModStateKey otherTarget = ModStateKey.of(
                candidates.isolatedModsDirectory(), "old.jar");

        Decision displayEnabled = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentValid(ModStateSnapshot.empty()
                        .with(otherTarget, ModEnabledState.DISABLED)),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING)));
        Decision displayDisabled = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentValid(ModStateSnapshot.empty()
                        .with(otherTarget, ModEnabledState.ENABLED)),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.DISABLED_FILE,
                        DiskState.MISSING)));

        assertCandidate(
                displayEnabled,
                Outcome.CANDIDATE_ENABLED_FILE,
                candidates.sharedModsDirectory(),
                "old.jar");
        assertCandidate(
                displayDisabled,
                Outcome.CANDIDATE_DISABLED_FILE,
                candidates.sharedModsDirectory(),
                "old.jar");
    }

    @Test
    void t36AmbiguityRemainsWhenOneDirectoryHasExplicitState() {
        CandidateDirectories candidates = candidateDirectories("t36");
        ModStateKey sharedTarget = ModStateKey.of(
                candidates.sharedModsDirectory(), "old.jar");
        Decision decision = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentValid(ModStateSnapshot.empty()
                        .with(sharedTarget, ModEnabledState.ENABLED)),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.ENABLED_FILE)));

        assertUnresolved(decision, Outcome.UNRESOLVED_AMBIGUOUS);
    }

    @Test
    void t37PlanningDoesNotMutateCurrentSnapshot() {
        CandidateDirectories candidates = candidateDirectories("t37");
        ModStateKey sharedTarget = ModStateKey.of(
                candidates.sharedModsDirectory(), "old.jar");
        ModStateKey unrelated = ModStateKey.of(
                dir("t37/other-mods"), "other.jar");
        ModStateSnapshot before = ModStateSnapshot.empty()
                .with(unrelated, ModEnabledState.ENABLED)
                .with(sharedTarget, ModEnabledState.DISABLED);
        Map<ModStateKey, ModEnabledState> beforeStates =
                new LinkedHashMap<>(before.states());
        ModStateSnapshotCodec.Decoded current = currentValid(before);

        Decision decision = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                current,
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING)));

        assertKeepExplicit(
                decision, Outcome.KEEP_EXPLICIT_DISABLED, sharedTarget);
        assertEquals(before, current.snapshot().orElseThrow());
        assertEquals(beforeStates, current.snapshot().orElseThrow().states());
    }

    @Test
    void t38SharedNoneInstancesTargetSameKey() {
        MigrationPlan plan = planSharedNone("t38", currentAbsent());

        assertEquals(2, plan.decisions().size());
        Decision first = plan.decisions().get(0);
        Decision second = plan.decisions().get(1);
        assertEquals(Outcome.CANDIDATE_ENABLED_FILE, first.outcome());
        assertEquals(Outcome.CANDIDATE_ENABLED_FILE, second.outcome());
        assertEquals(first.target(), second.target());
        assertEquals(
                Optional.of(ModStateKey.of(dir("t38/shared-mods"), "old.jar")),
                first.target());
    }

    @Test
    void t39SharedNoneInstancesKeepDistinctSources() {
        MigrationPlan plan = planSharedNone("t39", currentAbsent());

        assertEquals(2, plan.decisions().size());
        assertEquals("instance-a", plan.decisions().get(0).legacyInstanceKey());
        assertEquals("instance-b", plan.decisions().get(1).legacyInstanceKey());
        assertEquals(plan.decisions().get(0).target(), plan.decisions().get(1).target());
    }

    @Test
    void t40SharedTargetExplicitEnabledProtectedForBoth() {
        ModStateKey target = ModStateKey.of(dir("t40/shared-mods"), "old.jar");
        ModStateSnapshot current = ModStateSnapshot.empty()
                .with(target, ModEnabledState.ENABLED);

        MigrationPlan plan = planSharedNone("t40", currentValid(current));

        assertEquals(2, plan.decisions().size());
        assertKeepExplicit(
                plan.decisions().get(0), Outcome.KEEP_EXPLICIT_ENABLED, target);
        assertKeepExplicit(
                plan.decisions().get(1), Outcome.KEEP_EXPLICIT_ENABLED, target);
    }

    @Test
    void t41TwoFullInstancesTargetDifferentDirectories() {
        Path shared = dir("t41/shared-mods");
        CandidateDirectories a = new CandidateDirectories(
                shared, dir("t41/versions/A/mods"));
        CandidateDirectories b = new CandidateDirectories(
                shared, dir("t41/versions/B/mods"));
        Map<String, CandidateDirectories> known = new LinkedHashMap<>();
        known.put("instance-a", a);
        known.put("instance-b", b);
        Map<ModStateKey, DiskState> observations = new LinkedHashMap<>();
        putPairObservation(
                observations,
                a.sharedModsDirectory(),
                a.isolatedModsDirectory(),
                "old.jar",
                DiskState.MISSING,
                DiskState.ENABLED_FILE);
        putPairObservation(
                observations,
                b.sharedModsDirectory(),
                b.isolatedModsDirectory(),
                "old.jar",
                DiskState.MISSING,
                DiskState.ENABLED_FILE);
        Map<String, List<String>> states = new LinkedHashMap<>();
        states.put("instance-a", List.of("old.jar"));
        states.put("instance-b", List.of("old.jar"));

        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(states), currentAbsent(), known, observations);

        assertEquals(2, plan.decisions().size());
        assertCandidate(
                plan.decisions().get(0),
                Outcome.CANDIDATE_ENABLED_FILE,
                a.isolatedModsDirectory(),
                "old.jar");
        assertCandidate(
                plan.decisions().get(1),
                Outcome.CANDIDATE_ENABLED_FILE,
                b.isolatedModsDirectory(),
                "old.jar");
        assertNotEquals(
                plan.decisions().get(0).target(),
                plan.decisions().get(1).target());
    }

    @Test
    void t42IdenticalCandidateDirectoriesAreDeduplicated() {
        Path mods = dir("t42/mods");
        CandidateDirectories candidates = new CandidateDirectories(mods, mods);

        assertEquals(List.of(mods), candidates.distinctDirectories());
        assertThrows(IllegalArgumentException.class,
                () -> new CandidateDirectories(Path.of("relative"), mods));
        assertThrows(UnsupportedOperationException.class,
                () -> candidates.distinctDirectories().add(mods));
    }

    @Test
    void t43DeduplicatedDirectoryUniqueFileIsCandidate() {
        Path mods = dir("t43/mods");
        CandidateDirectories candidates = new CandidateDirectories(mods, mods);
        ModStateKey key = ModStateKey.of(mods, "old.jar");

        Decision enabled = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                Map.of(key, DiskState.ENABLED_FILE)));
        Decision disabled = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                Map.of(key, DiskState.DISABLED_FILE)));

        assertCandidate(enabled, Outcome.CANDIDATE_ENABLED_FILE, mods, "old.jar");
        assertCandidate(disabled, Outcome.CANDIDATE_DISABLED_FILE, mods, "old.jar");
    }

    @Test
    void t44DeduplicatedDirectoryUnresolvedStates() {
        Path mods = dir("t44/mods");
        CandidateDirectories candidates = new CandidateDirectories(mods, mods);
        ModStateKey key = ModStateKey.of(mods, "old.jar");

        assertUnresolved(
                onlyDecision(planSingle(
                        "instance-a",
                        "old.jar",
                        currentAbsent(),
                        candidates,
                        Map.of(key, DiskState.MISSING))),
                Outcome.UNRESOLVED_MISSING);
        assertUnresolved(
                onlyDecision(planSingle(
                        "instance-a",
                        "old.jar",
                        currentAbsent(),
                        candidates,
                        Map.of(key, DiskState.CONFLICT))),
                Outcome.UNRESOLVED_CONFLICT);
        assertUnresolved(
                onlyDecision(planSingle(
                        "instance-a",
                        "old.jar",
                        currentAbsent(),
                        candidates,
                        Map.of(key, DiskState.UNAVAILABLE))),
                Outcome.UNRESOLVED_UNAVAILABLE);
    }

    @Test
    void t45EquivalentDottedAndDotDotPathsDeduplicate() {
        Path canonical = dir("t45/game/mods");
        Path dotted = temp.resolve("t45").resolve("game")
                .resolve(".").resolve("mods").toAbsolutePath();
        Path dotDot = temp.resolve("t45").resolve("game").resolve("sub")
                .resolve("..").resolve("mods").toAbsolutePath();
        assertNotEquals(canonical, dotted);
        assertNotEquals(canonical, dotDot);

        CandidateDirectories candidates = new CandidateDirectories(dotted, dotDot);
        assertEquals(List.of(canonical), candidates.distinctDirectories());

        Decision decision = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                Map.of(ModStateKey.of(canonical, "old.jar"),
                        DiskState.ENABLED_FILE)));
        assertCandidate(
                decision, Outcome.CANDIDATE_ENABLED_FILE, canonical, "old.jar");
    }

    @Test
    void t46DuplicateHistoryFileNameProducesSingleDecision() {
        CandidateDirectories candidates = candidateDirectories("t46");
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(Map.of(
                        "instance-a", List.of("old.jar", "old.jar"))),
                currentAbsent(),
                Map.of("instance-a", candidates),
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING));

        Decision decision = onlyDecision(plan);
        assertCandidate(
                decision,
                Outcome.CANDIDATE_ENABLED_FILE,
                candidates.sharedModsDirectory(),
                "old.jar");
    }

    @Test
    void t47DifferentInstancesSameFileNameProduceTwoDecisions() {
        CandidateDirectories a = candidateDirectories("t47-a");
        CandidateDirectories b = candidateDirectories("t47-b");
        Map<String, CandidateDirectories> known = new LinkedHashMap<>();
        known.put("instance-a", a);
        known.put("instance-b", b);
        Map<ModStateKey, DiskState> observations = new LinkedHashMap<>();
        putPairObservation(
                observations,
                a.sharedModsDirectory(),
                a.isolatedModsDirectory(),
                "old.jar",
                DiskState.ENABLED_FILE,
                DiskState.MISSING);
        putPairObservation(
                observations,
                b.sharedModsDirectory(),
                b.isolatedModsDirectory(),
                "old.jar",
                DiskState.ENABLED_FILE,
                DiskState.MISSING);
        Map<String, List<String>> states = new LinkedHashMap<>();
        states.put("instance-a", List.of("old.jar"));
        states.put("instance-b", List.of("old.jar"));

        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(states), currentAbsent(), known, observations);

        assertEquals(2, plan.decisions().size());
        assertEquals("instance-a", plan.decisions().get(0).legacyInstanceKey());
        assertEquals("instance-b", plan.decisions().get(1).legacyInstanceKey());
        assertNotEquals(
                plan.decisions().get(0).target(),
                plan.decisions().get(1).target());
    }

    @Test
    void t48MapInsertionOrderDoesNotChangePlan() {
        CandidateDirectories a = candidateDirectories("t48-a");
        CandidateDirectories b = candidateDirectories("t48-b");
        Map<String, CandidateDirectories> knownOne = new LinkedHashMap<>();
        knownOne.put("instance-a", a);
        knownOne.put("instance-b", b);
        Map<String, CandidateDirectories> knownTwo = new LinkedHashMap<>();
        knownTwo.put("instance-b", b);
        knownTwo.put("instance-a", a);

        Map<String, List<String>> statesOne = new LinkedHashMap<>();
        statesOne.put("instance-a", List.of("second.jar"));
        statesOne.put("instance-b", List.of("first.jar"));
        Map<String, List<String>> statesTwo = new LinkedHashMap<>();
        statesTwo.put("instance-b", List.of("first.jar"));
        statesTwo.put("instance-a", List.of("second.jar"));

        Map<ModStateKey, DiskState> observationsOne = new LinkedHashMap<>();
        putPairObservation(
                observationsOne, a.sharedModsDirectory(), a.isolatedModsDirectory(),
                "second.jar", DiskState.ENABLED_FILE, DiskState.MISSING);
        putPairObservation(
                observationsOne, b.sharedModsDirectory(), b.isolatedModsDirectory(),
                "first.jar", DiskState.ENABLED_FILE, DiskState.MISSING);
        Map<ModStateKey, DiskState> observationsTwo = new LinkedHashMap<>();
        putPairObservation(
                observationsTwo, b.sharedModsDirectory(), b.isolatedModsDirectory(),
                "first.jar", DiskState.ENABLED_FILE, DiskState.MISSING);
        putPairObservation(
                observationsTwo, a.sharedModsDirectory(), a.isolatedModsDirectory(),
                "second.jar", DiskState.ENABLED_FILE, DiskState.MISSING);

        MigrationPlan first = ModStateMigrationPlanner.plan(
                legacyStates(statesOne), currentAbsent(), knownOne, observationsOne);
        MigrationPlan second = ModStateMigrationPlanner.plan(
                legacyStates(statesTwo), currentAbsent(), knownTwo, observationsTwo);

        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
    }

    @Test
    void t49RepeatedPlanningIsDeterministic() {
        CandidateDirectories candidates = candidateDirectories("t49");
        LegacyModStateCodec.Decoded legacy =
                legacyStates(Map.of("instance-a", List.of("old.jar")));
        Map<String, CandidateDirectories> known = Map.of("instance-a", candidates);
        Map<ModStateKey, DiskState> observations = observations(
                candidates.sharedModsDirectory(),
                candidates.isolatedModsDirectory(),
                "old.jar",
                DiskState.ENABLED_FILE,
                DiskState.MISSING);
        MigrationPlan expected = ModStateMigrationPlanner.plan(
                legacy, currentAbsent(), known, observations);

        for (int iteration = 0; iteration < 100; iteration++) {
            assertEquals(expected, ModStateMigrationPlanner.plan(
                    legacy, currentAbsent(), known, observations));
        }
    }

    @Test
    void t50DecisionsSortByInstanceKeyThenFileName() {
        CandidateDirectories a = candidateDirectories("t50-a");
        CandidateDirectories b = candidateDirectories("t50-b");
        Map<String, CandidateDirectories> known = new LinkedHashMap<>();
        known.put("b-key", b);
        known.put("a-key", a);
        Map<String, List<String>> states = new LinkedHashMap<>();
        states.put("b-key", List.of("b.jar", "A.jar"));
        states.put("a-key", List.of("z.jar", "A.jar", "a.jar"));
        Map<ModStateKey, DiskState> observations = new LinkedHashMap<>();
        putPairObservation(
                observations, a.sharedModsDirectory(), a.isolatedModsDirectory(),
                "z.jar", DiskState.ENABLED_FILE, DiskState.MISSING);
        putPairObservation(
                observations, a.sharedModsDirectory(), a.isolatedModsDirectory(),
                "A.jar", DiskState.ENABLED_FILE, DiskState.MISSING);
        putPairObservation(
                observations, a.sharedModsDirectory(), a.isolatedModsDirectory(),
                "a.jar", DiskState.ENABLED_FILE, DiskState.MISSING);
        putPairObservation(
                observations, b.sharedModsDirectory(), b.isolatedModsDirectory(),
                "b.jar", DiskState.ENABLED_FILE, DiskState.MISSING);
        putPairObservation(
                observations, b.sharedModsDirectory(), b.isolatedModsDirectory(),
                "A.jar", DiskState.ENABLED_FILE, DiskState.MISSING);

        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(states), currentAbsent(), known, observations);

        List<String> actual = new ArrayList<>();
        for (Decision decision : plan.decisions()) {
            actual.add(decision.legacyInstanceKey()
                    + "|" + decision.legacyFileName());
        }
        assertEquals(List.of(
                "a-key|A.jar",
                "a-key|a.jar",
                "a-key|z.jar",
                "b-key|A.jar",
                "b-key|b.jar"
        ), actual);
    }

    @Test
    void t51PlanIsIndependentOfLaterInputMutation() {
        CandidateDirectories candidates = candidateDirectories("t51");
        Map<String, CandidateDirectories> known = new LinkedHashMap<>();
        known.put("instance-a", candidates);
        Map<ModStateKey, DiskState> observations = new LinkedHashMap<>(observations(
                candidates.sharedModsDirectory(),
                candidates.isolatedModsDirectory(),
                "old.jar",
                DiskState.ENABLED_FILE,
                DiskState.MISSING));
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(Map.of("instance-a", List.of("old.jar"))),
                currentAbsent(),
                known,
                observations);
        Decision expected = onlyDecision(plan);

        known.clear();
        observations.clear();
        known.put("other", candidateDirectories("t51-other"));
        observations.put(
                ModStateKey.of(dir("t51/other-mods"), "other.jar"),
                DiskState.CONFLICT);

        assertEquals(1, plan.decisions().size());
        assertEquals(expected, plan.decisions().get(0));
    }

    @Test
    void t52DecisionsAreUnmodifiable() {
        MigrationPlan plan = planPair(
                "t52", DiskState.ENABLED_FILE, DiskState.MISSING);
        Decision decision = onlyDecision(plan);

        assertThrows(UnsupportedOperationException.class,
                () -> plan.decisions().add(decision));
        assertThrows(UnsupportedOperationException.class,
                () -> plan.decisions().remove(0));
        assertThrows(UnsupportedOperationException.class,
                () -> plan.decisions().clear());
    }

    @Test
    void t53CandidatesAreUnmodifiable() {
        MigrationPlan plan = planPair(
                "t53", DiskState.ENABLED_FILE, DiskState.MISSING);
        Decision decision = onlyDecision(plan);
        List<Decision> candidates = plan.candidates();

        assertFalse(candidates.isEmpty());
        assertThrows(UnsupportedOperationException.class,
                () -> candidates.add(decision));
        assertThrows(UnsupportedOperationException.class,
                () -> candidates.remove(0));
        assertThrows(UnsupportedOperationException.class,
                () -> candidates.clear());
    }

    @Test
    void t54MigrationPlanDefensivelyCopiesDecisions() {
        ModStateKey target = ModStateKey.of(dir("t54/mods"), "old.jar");
        Decision decision = new Decision(
                "instance-a",
                "old.jar",
                Outcome.CANDIDATE_ENABLED_FILE,
                Optional.of(target));
        List<Decision> mutable = new ArrayList<>();
        mutable.add(decision);

        MigrationPlan plan = new MigrationPlan(PlanStatus.READY, mutable);
        mutable.clear();

        assertEquals(1, plan.decisions().size());
        assertEquals(decision, plan.decisions().get(0));
    }

    @Test
    void t55DecisionRejectsInvalidOutcomeTargetCombinations() {
        ModStateKey target = ModStateKey.of(dir("t55/mods"), "old.jar");
        ModStateKey differentName = ModStateKey.of(dir("t55/mods"), "new.jar");

        assertThrows(IllegalArgumentException.class, () -> new Decision(
                "instance-a",
                "old.jar",
                Outcome.CANDIDATE_ENABLED_FILE,
                Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new Decision(
                "instance-a",
                "old.jar",
                Outcome.KEEP_EXPLICIT_DISABLED,
                Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new Decision(
                "instance-a",
                "old.jar",
                Outcome.UNRESOLVED_MISSING,
                Optional.of(target)));
        assertThrows(IllegalArgumentException.class, () -> new Decision(
                "instance-a",
                "old.jar",
                Outcome.UNRESOLVED_UNKNOWN_INSTANCE,
                Optional.of(target)));
        assertThrows(IllegalArgumentException.class, () -> new Decision(
                "instance-a",
                "old.jar",
                Outcome.CANDIDATE_DISABLED_FILE,
                Optional.of(differentName)));

        Decision valid = new Decision(
                "instance-a",
                "old.jar",
                Outcome.CANDIDATE_ENABLED_FILE,
                Optional.of(target));
        assertTrue(valid.isCandidate());
    }

    @Test
    void t56BlockedPlanRejectsNonEmptyDecisions() {
        Decision decision = new Decision(
                "instance-a",
                "old.jar",
                Outcome.UNRESOLVED_MISSING,
                Optional.empty());

        for (PlanStatus status : List.of(
                PlanStatus.BLOCKED_LEGACY_PARTIAL,
                PlanStatus.BLOCKED_LEGACY_INVALID,
                PlanStatus.BLOCKED_CURRENT_INVALID,
                PlanStatus.BLOCKED_CURRENT_UNSUPPORTED,
                PlanStatus.BLOCKED_HISTORY_INVALID,
                PlanStatus.BLOCKED_HISTORY_UNSUPPORTED)) {
            assertThrows(IllegalArgumentException.class,
                    () -> new MigrationPlan(status, List.of(decision)));
        }
        assertEquals(1, new MigrationPlan(PlanStatus.READY, List.of(decision))
                .decisions().size());
    }

    @Test
    void t57NullArgumentsAndCollectionElementsAreRejected() {
        CandidateDirectories candidates = candidateDirectories("t57");
        ModStateKey observationKey = ModStateKey.of(
                candidates.sharedModsDirectory(), "old.jar");

        assertThrows(NullPointerException.class, () -> ModStateMigrationPlanner.plan(
                null, currentAbsent(), Map.of(), Map.of()));
        assertThrows(NullPointerException.class, () -> ModStateMigrationPlanner.plan(
                legacyAbsent(), null, Map.of(), Map.of()));
        assertThrows(NullPointerException.class, () -> ModStateMigrationPlanner.plan(
                legacyAbsent(), currentAbsent(), null, Map.of()));
        assertThrows(NullPointerException.class, () -> ModStateMigrationPlanner.plan(
                legacyAbsent(), currentAbsent(), Map.of(), null));

        Map<String, CandidateDirectories> nullKnownKey = new LinkedHashMap<>();
        nullKnownKey.put(null, candidates);
        assertThrows(NullPointerException.class, () -> ModStateMigrationPlanner.plan(
                legacyAbsent(), currentAbsent(), nullKnownKey, Map.of()));
        Map<String, CandidateDirectories> nullKnownValue = new LinkedHashMap<>();
        nullKnownValue.put("instance-a", null);
        assertThrows(NullPointerException.class, () -> ModStateMigrationPlanner.plan(
                legacyAbsent(), currentAbsent(), nullKnownValue, Map.of()));

        Map<ModStateKey, DiskState> nullObservationKey = new LinkedHashMap<>();
        nullObservationKey.put(null, DiskState.MISSING);
        assertThrows(NullPointerException.class, () -> ModStateMigrationPlanner.plan(
                legacyAbsent(), currentAbsent(), Map.of(), nullObservationKey));
        Map<ModStateKey, DiskState> nullObservationValue = new LinkedHashMap<>();
        nullObservationValue.put(observationKey, null);
        assertThrows(NullPointerException.class, () -> ModStateMigrationPlanner.plan(
                legacyAbsent(), currentAbsent(), Map.of(), nullObservationValue));

        assertThrows(NullPointerException.class, () -> new CandidateDirectories(
                null, dir("t57/isolated")));
        assertThrows(NullPointerException.class, () -> new CandidateDirectories(
                dir("t57/shared"), null));
        assertThrows(NullPointerException.class, () -> new Decision(
                null, "old.jar", Outcome.UNRESOLVED_MISSING, Optional.empty()));
        assertThrows(NullPointerException.class, () -> new Decision(
                "instance-a", null, Outcome.UNRESOLVED_MISSING, Optional.empty()));
        assertThrows(NullPointerException.class, () -> new Decision(
                "instance-a", "old.jar", null, Optional.empty()));
        assertThrows(NullPointerException.class, () -> new Decision(
                "instance-a", "old.jar", Outcome.UNRESOLVED_MISSING, null));
        assertThrows(NullPointerException.class,
                () -> new MigrationPlan(null, List.of()));
        assertThrows(NullPointerException.class,
                () -> new MigrationPlan(PlanStatus.READY, null));
        List<Decision> nullDecision = new ArrayList<>();
        nullDecision.add(null);
        assertThrows(NullPointerException.class,
                () -> new MigrationPlan(PlanStatus.READY, nullDecision));
    }

    @Test
    void t58CandidatesExcludeExplicitAndUnresolvedDecisions() {
        ModStateKey target = ModStateKey.of(dir("t58/mods"), "old.jar");
        Decision candidate = new Decision(
                "instance-a", "old.jar",
                Outcome.CANDIDATE_ENABLED_FILE, Optional.of(target));
        Decision keepEnabled = new Decision(
                "instance-b", "old.jar",
                Outcome.KEEP_EXPLICIT_ENABLED, Optional.of(target));
        Decision keepDisabled = new Decision(
                "instance-c", "old.jar",
                Outcome.KEEP_EXPLICIT_DISABLED, Optional.of(target));
        Decision unresolved = new Decision(
                "instance-d", "old.jar",
                Outcome.UNRESOLVED_MISSING, Optional.empty());

        MigrationPlan plan = new MigrationPlan(
                PlanStatus.READY,
                List.of(keepEnabled, candidate, unresolved, keepDisabled));

        assertEquals(List.of(candidate), plan.candidates());
        assertTrue(plan.hasUnresolved());
    }

    @Test
    void t59ReadyPlanReportsUnresolvedWithCandidates() {
        CandidateDirectories candidates = candidateDirectories("t59");
        Map<ModStateKey, DiskState> observations = new LinkedHashMap<>();
        putPairObservation(
                observations,
                candidates.sharedModsDirectory(),
                candidates.isolatedModsDirectory(),
                "candidate.jar",
                DiskState.ENABLED_FILE,
                DiskState.MISSING);
        putPairObservation(
                observations,
                candidates.sharedModsDirectory(),
                candidates.isolatedModsDirectory(),
                "missing.jar",
                DiskState.MISSING,
                DiskState.MISSING);
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(Map.of(
                        "instance-a",
                        List.of("candidate.jar", "missing.jar"))),
                currentAbsent(),
                Map.of("instance-a", candidates),
                observations);

        assertEquals(PlanStatus.READY, plan.status());
        assertEquals(2, plan.decisions().size());
        assertTrue(plan.hasUnresolved());
        assertEquals(1, plan.candidates().size());
        assertEquals("candidate.jar", plan.candidates().get(0).legacyFileName());
    }

    @Test
    void t60PlanningDoesNotCreateNonexistentDirectories() {
        Path missingRoot = temp.resolve("t60-nonexistent");
        Path shared = missingRoot.resolve("shared-mods");
        Path isolated = missingRoot.resolve("isolated-mods");
        CandidateDirectories candidates = new CandidateDirectories(shared, isolated);
        assertFalse(Files.exists(missingRoot));

        Decision decision = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                observations(
                        shared,
                        isolated,
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING)));

        assertCandidate(decision, Outcome.CANDIDATE_ENABLED_FILE, shared, "old.jar");
        assertFalse(Files.exists(missingRoot));
        assertFalse(Files.exists(shared));
        assertFalse(Files.exists(isolated));
    }

    @Test
    void t61HistoricalDisabledWithEnabledDiskFileIsCandidate() {
        CandidateDirectories candidates = candidateDirectories("t61");
        Decision decision = onlyDecision(planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING)));

        assertCandidate(
                decision,
                Outcome.CANDIDATE_ENABLED_FILE,
                candidates.sharedModsDirectory(),
                "old.jar");
        assertFalse(decision.keepsExplicitState());
    }

    @Test
    void t62DiskDisabledFileWithoutLegacyRecordProducesNoDecision() {
        CandidateDirectories candidates = candidateDirectories("t62");
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacyStates(Map.of()),
                currentAbsent(),
                Map.of("instance-a", candidates),
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.DISABLED_FILE,
                        DiskState.MISSING));

        assertReadyEmpty(plan);
    }

    @Test
    void t63ConflictingFilesProduceNoCandidate() {
        CandidateDirectories candidates = candidateDirectories("t63");
        MigrationPlan plan = planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.CONFLICT,
                        DiskState.MISSING));

        Decision decision = onlyDecision(plan);
        assertUnresolved(decision, Outcome.UNRESOLVED_CONFLICT);
        assertTrue(plan.candidates().isEmpty());
    }

    @Test
    void t64InvalidLegacyConfigCannotBypassWithEmptySnapshot() {
        LegacyModStateCodec.Decoded legacy = LegacyModStateCodec.decode("{not-json");
        assertEquals(LegacyModStateCodec.Status.INVALID, legacy.status());
        CandidateDirectories candidates = candidateDirectories("t64");

        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacy,
                currentValid(ModStateSnapshot.empty()),
                Map.of("instance-a", candidates),
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.ENABLED_FILE,
                        DiskState.MISSING));

        assertBlocked(plan, PlanStatus.BLOCKED_LEGACY_INVALID);
    }

    @Test
    void t65RealCodecFixturesPlanCandidate() {
        Path game = dir("t65/game");
        String legacyKey = SettingsCodec.instanceKey(game, "A");
        LegacyModStateCodec.Decoded legacy = LegacyModStateCodec.decode(
                "{\"" + legacyKey + "\":[\"old.jar\"]}");
        assertEquals(LegacyModStateCodec.Status.VALID, legacy.status());

        ModStateSnapshotCodec.Decoded current =
                ModStateSnapshotCodec.decode("{\"version\":1,\"entries\":[]}");
        assertEquals(ModStateSnapshotCodec.Status.VALID, current.status());

        CandidateDirectories candidates = candidateDirectories("t65");
        MigrationPlan plan = ModStateMigrationPlanner.plan(
                legacy,
                current,
                Map.of(legacyKey, candidates),
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        DiskState.DISABLED_FILE,
                        DiskState.MISSING));

        Decision decision = onlyDecision(plan);
        assertEquals(legacyKey, decision.legacyInstanceKey());
        assertCandidate(
                decision,
                Outcome.CANDIDATE_DISABLED_FILE,
                candidates.sharedModsDirectory(),
                "old.jar");
    }

    @Test
    void t66RealPartialAndInvalidCodecResultsKeepPriority() {
        LegacyModStateCodec.Decoded legacyPartial =
                LegacyModStateCodec.decode("{\"instance-a\":[\"old.jar\",null]}");
        assertEquals(LegacyModStateCodec.Status.PARTIAL, legacyPartial.status());
        ModStateSnapshotCodec.Decoded currentInvalid =
                ModStateSnapshotCodec.decode("{not-json");
        assertEquals(ModStateSnapshotCodec.Status.INVALID, currentInvalid.status());
        ModStateSnapshotCodec.Decoded currentUnsupported =
                ModStateSnapshotCodec.decode("{\"version\":2,\"entries\":[]}");
        assertEquals(
                ModStateSnapshotCodec.Status.UNSUPPORTED_VERSION,
                currentUnsupported.status());
        ModStateSnapshotCodec.Decoded currentValidEmpty =
                ModStateSnapshotCodec.decode("{\"version\":1,\"entries\":[]}");
        assertEquals(ModStateSnapshotCodec.Status.VALID, currentValidEmpty.status());

        CandidateDirectories candidates = candidateDirectories("t66");
        Map<String, CandidateDirectories> known = Map.of("instance-a", candidates);
        Map<ModStateKey, DiskState> observations = observations(
                candidates.sharedModsDirectory(),
                candidates.isolatedModsDirectory(),
                "old.jar",
                DiskState.ENABLED_FILE,
                DiskState.MISSING);

        assertBlocked(
                ModStateMigrationPlanner.plan(
                        legacyPartial, currentInvalid, known, observations),
                PlanStatus.BLOCKED_CURRENT_INVALID);
        assertBlocked(
                ModStateMigrationPlanner.plan(
                        legacyPartial, currentUnsupported, known, observations),
                PlanStatus.BLOCKED_CURRENT_UNSUPPORTED);
        assertBlocked(
                ModStateMigrationPlanner.plan(
                        legacyPartial, currentValidEmpty, known, observations),
                PlanStatus.BLOCKED_LEGACY_PARTIAL);
    }

    @Test
    void t67HistoryInvalidBlocksValidLegacyAndCurrent() {
        LegacyModStateCodec.Decoded legacy = legacyStates(
                Map.of("instance-a", List.of("old.jar")));
        ModStateSnapshotCodec.Decoded current =
                currentValid(ModStateSnapshot.empty());

        assertEquals(PlanStatus.READY, ModStateMigrationPlanner.resolveStatus(
                legacy, current, historyAbsent()));
        assertEquals(PlanStatus.READY, ModStateMigrationPlanner.resolveStatus(
                legacy, current, historyValid()));
        assertEquals(PlanStatus.BLOCKED_HISTORY_INVALID,
                ModStateMigrationPlanner.resolveStatus(
                        legacy, current, historyInvalid()));
    }

    @Test
    void t68HistoryUnsupportedBlocksValidLegacyAndCurrent() {
        LegacyModStateCodec.Decoded legacy = legacyAbsent();
        ModStateSnapshotCodec.Decoded current = currentAbsent();

        assertEquals(PlanStatus.BLOCKED_HISTORY_UNSUPPORTED,
                ModStateMigrationPlanner.resolveStatus(
                        legacy, current, historyUnsupported()));
    }

    @Test
    void t69CurrentInvalidTakesPriorityOverHistoryInvalid() {
        assertEquals(PlanStatus.BLOCKED_CURRENT_INVALID,
                ModStateMigrationPlanner.resolveStatus(
                        legacyAbsent(), currentInvalid(), historyInvalid()));
        assertEquals(PlanStatus.BLOCKED_CURRENT_UNSUPPORTED,
                ModStateMigrationPlanner.resolveStatus(
                        legacyAbsent(), currentUnsupported(), historyInvalid()));
    }

    @Test
    void t70LegacyPartialTakesPriorityOverHistoryInvalid() {
        LegacyModStateCodec.Decoded legacy = legacyPartial(
                Map.of("instance-a", List.of("old.jar")));

        assertEquals(PlanStatus.BLOCKED_LEGACY_PARTIAL,
                ModStateMigrationPlanner.resolveStatus(
                        legacy, currentValid(ModStateSnapshot.empty()),
                        historyInvalid()));
        assertEquals(PlanStatus.BLOCKED_LEGACY_INVALID,
                ModStateMigrationPlanner.resolveStatus(
                        legacyInvalid(), currentAbsent(), historyInvalid()));
    }

    private Path dir(String relative) {
        return temp.resolve(relative).toAbsolutePath().normalize();
    }

    private CandidateDirectories candidateDirectories(String name) {
        return new CandidateDirectories(
                dir(name + "/shared-mods"),
                dir(name + "/isolated-mods"));
    }

    private MigrationPlan planPair(
            String name,
            DiskState sharedState,
            DiskState isolatedState
    ) {
        CandidateDirectories candidates = candidateDirectories(name);
        return planSingle(
                "instance-a",
                "old.jar",
                currentAbsent(),
                candidates,
                observations(
                        candidates.sharedModsDirectory(),
                        candidates.isolatedModsDirectory(),
                        "old.jar",
                        sharedState,
                        isolatedState));
    }

    private MigrationPlan planSharedNone(
            String name,
            ModStateSnapshotCodec.Decoded current
    ) {
        Path shared = dir(name + "/shared-mods");
        CandidateDirectories a = new CandidateDirectories(
                shared, dir(name + "/versions/A/mods"));
        CandidateDirectories b = new CandidateDirectories(
                shared, dir(name + "/versions/B/mods"));
        Map<String, CandidateDirectories> known = new LinkedHashMap<>();
        known.put("instance-a", a);
        known.put("instance-b", b);
        Map<ModStateKey, DiskState> observations = new LinkedHashMap<>();
        observations.put(
                ModStateKey.of(shared, "old.jar"), DiskState.ENABLED_FILE);
        observations.put(
                ModStateKey.of(a.isolatedModsDirectory(), "old.jar"),
                DiskState.MISSING);
        observations.put(
                ModStateKey.of(b.isolatedModsDirectory(), "old.jar"),
                DiskState.MISSING);
        Map<String, List<String>> states = new LinkedHashMap<>();
        states.put("instance-a", List.of("old.jar"));
        states.put("instance-b", List.of("old.jar"));
        return ModStateMigrationPlanner.plan(
                legacyStates(states), current, known, observations);
    }

    private MigrationPlan planSingle(
            String legacyKey,
            String fileName,
            ModStateSnapshotCodec.Decoded current,
            CandidateDirectories candidates,
            Map<ModStateKey, DiskState> observations
    ) {
        return ModStateMigrationPlanner.plan(
                legacyStates(Map.of(legacyKey, List.of(fileName))),
                current,
                Map.of(legacyKey, candidates),
                observations);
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
                LegacyModStateCodec.Status.PARTIAL,
                states,
                List.of("历史配置部分损坏"));
    }

    private static LegacyModStateCodec.Decoded legacyInvalid() {
        return new LegacyModStateCodec.Decoded(
                LegacyModStateCodec.Status.INVALID,
                Map.of(),
                List.of("历史配置损坏"));
    }

    private static LegacyModStateCodec.Decoded legacyAbsent() {
        return new LegacyModStateCodec.Decoded(
                LegacyModStateCodec.Status.ABSENT, Map.of(), List.of());
    }

    private static ModStateSnapshotCodec.Decoded currentAbsent() {
        return new ModStateSnapshotCodec.Decoded(
                ModStateSnapshotCodec.Status.ABSENT,
                Optional.empty(),
                List.of());
    }

    private static ModStateSnapshotCodec.Decoded currentValid(
            ModStateSnapshot snapshot
    ) {
        return new ModStateSnapshotCodec.Decoded(
                ModStateSnapshotCodec.Status.VALID,
                Optional.of(snapshot),
                List.of());
    }

    private static ModStateSnapshotCodec.Decoded currentInvalid() {
        return new ModStateSnapshotCodec.Decoded(
                ModStateSnapshotCodec.Status.INVALID,
                Optional.empty(),
                List.of("新配置损坏"));
    }

    private static ModStateSnapshotCodec.Decoded currentUnsupported() {
        return new ModStateSnapshotCodec.Decoded(
                ModStateSnapshotCodec.Status.UNSUPPORTED_VERSION,
                Optional.empty(),
                List.of("新配置版本不支持"));
    }

    private static ModStateMigrationHistoryCodec.Decoded historyAbsent() {
        return new ModStateMigrationHistoryCodec.Decoded(
                ModStateMigrationHistoryCodec.Status.ABSENT,
                Optional.empty(),
                List.of());
    }

    private static ModStateMigrationHistoryCodec.Decoded historyValid() {
        return new ModStateMigrationHistoryCodec.Decoded(
                ModStateMigrationHistoryCodec.Status.VALID,
                Optional.of(ModStateMigrationHistory.empty()),
                List.of());
    }

    private static ModStateMigrationHistoryCodec.Decoded historyInvalid() {
        return new ModStateMigrationHistoryCodec.Decoded(
                ModStateMigrationHistoryCodec.Status.INVALID,
                Optional.empty(),
                List.of("迁移历史损坏"));
    }

    private static ModStateMigrationHistoryCodec.Decoded historyUnsupported() {
        return new ModStateMigrationHistoryCodec.Decoded(
                ModStateMigrationHistoryCodec.Status.UNSUPPORTED_VERSION,
                Optional.empty(),
                List.of("迁移历史版本不支持"));
    }

    private static Map<ModStateKey, DiskState> observations(
            Path shared,
            Path isolated,
            String fileName,
            DiskState sharedState,
            DiskState isolatedState
    ) {
        Map<ModStateKey, DiskState> result = new LinkedHashMap<>();
        putPairObservation(
                result, shared, isolated, fileName, sharedState, isolatedState);
        return result;
    }

    private static void putPairObservation(
            Map<ModStateKey, DiskState> observations,
            Path shared,
            Path isolated,
            String fileName,
            DiskState sharedState,
            DiskState isolatedState
    ) {
        ModStateKey sharedKey = ModStateKey.of(shared, fileName);
        observations.put(sharedKey, sharedState);
        ModStateKey isolatedKey = ModStateKey.of(isolated, fileName);
        observations.putIfAbsent(isolatedKey, isolatedState);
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

    private static void assertReadyEmpty(MigrationPlan plan) {
        assertEquals(PlanStatus.READY, plan.status());
        assertFalse(plan.isBlocked());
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
        assertEquals(
                Optional.of(ModStateKey.of(directory, fileName)),
                decision.target());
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

    private static String label(String value) {
        return value.replace("\0", "<NUL>")
                .replace("\n", "<LF>")
                .replace("\r", "<CR>")
                .replace("\t", "<TAB>");
    }
}
