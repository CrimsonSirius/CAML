package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Decision;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.MigrationPlan;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Outcome;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 将迁移计划合并为候选快照，不执行任何持久化操作。
 */
final class ModStateMigrationMerger {
    private ModStateMigrationMerger() {
    }

    record MergeResult(
            ModStateSnapshot snapshot,
            Set<ModStateKey> addedKeys,
            List<Decision> deferred
    ) {
        MergeResult {
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(addedKeys, "addedKeys");
            Objects.requireNonNull(deferred, "deferred");
            Set<ModStateKey> copiedAddedKeys = new LinkedHashSet<>();
            for (ModStateKey key : addedKeys) {
                copiedAddedKeys.add(Objects.requireNonNull(key, "added key"));
            }
            addedKeys = Collections.unmodifiableSet(copiedAddedKeys);
            deferred = List.copyOf(deferred);
        }

        boolean hasDeferred() {
            return !deferred.isEmpty();
        }
    }

    static MergeResult merge(
            ModStateSnapshot current,
            MigrationPlan plan
    ) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(plan, "plan");
        if (plan.isBlocked()) {
            throw new IllegalArgumentException("不能合并 BLOCKED 迁移计划");
        }

        Map<ModStateKey, ModEnabledState> merged =
                new LinkedHashMap<>(current.states());
        Set<ModStateKey> addedKeys = new LinkedHashSet<>();
        List<Decision> deferred = new ArrayList<>();
        Map<ModStateKey, Outcome> candidateOutcomes = new LinkedHashMap<>();

        for (Decision decision : plan.decisions()) {
            Objects.requireNonNull(decision, "decision");
            switch (decision.outcome()) {
                case CANDIDATE_DISABLED_FILE -> {
                    ModStateKey target = decision.target().orElseThrow();
                    validateCandidate(
                            current,
                            candidateOutcomes,
                            target,
                            Outcome.CANDIDATE_DISABLED_FILE);
                    if (merged.putIfAbsent(target, ModEnabledState.DISABLED) == null) {
                        addedKeys.add(target);
                    }
                }
                case CANDIDATE_ENABLED_FILE -> {
                    ModStateKey target = decision.target().orElseThrow();
                    validateCandidate(
                            current,
                            candidateOutcomes,
                            target,
                            Outcome.CANDIDATE_ENABLED_FILE);
                    deferred.add(decision);
                }
                case KEEP_EXPLICIT_ENABLED -> validateExplicitState(
                        current, decision, ModEnabledState.ENABLED);
                case KEEP_EXPLICIT_DISABLED -> validateExplicitState(
                        current, decision, ModEnabledState.DISABLED);
                case UNRESOLVED_UNKNOWN_INSTANCE,
                     UNRESOLVED_INVALID_NAME,
                     UNRESOLVED_MISSING,
                     UNRESOLVED_AMBIGUOUS,
                     UNRESOLVED_CONFLICT,
                     UNRESOLVED_UNAVAILABLE -> deferred.add(decision);
            }
        }

        ModStateSnapshot snapshot = addedKeys.isEmpty()
                ? current
                : ModStateSnapshot.of(merged);
        return new MergeResult(snapshot, addedKeys, deferred);
    }

    private static void validateCandidate(
            ModStateSnapshot current,
            Map<ModStateKey, Outcome> candidateOutcomes,
            ModStateKey target,
            Outcome outcome
    ) {
        if (current.contains(target)) {
            throw new IllegalArgumentException(
                    "候选目标已存在于当前快照: " + target.baseFileName());
        }
        Outcome previous = candidateOutcomes.putIfAbsent(target, outcome);
        if (previous != null && previous != outcome) {
            throw new IllegalArgumentException(
                    "同一目标存在相反的候选决策: " + target.baseFileName());
        }
    }

    private static void validateExplicitState(
            ModStateSnapshot current,
            Decision decision,
            ModEnabledState expected
    ) {
        ModStateKey target = decision.target().orElseThrow();
        ModEnabledState actual = current.find(target).orElseThrow(
                () -> new IllegalArgumentException(
                        "显式状态目标不存在: " + target.baseFileName()));
        if (actual != expected) {
            throw new IllegalArgumentException(
                    "显式状态与迁移决策矛盾: " + target.baseFileName());
        }
    }
}
