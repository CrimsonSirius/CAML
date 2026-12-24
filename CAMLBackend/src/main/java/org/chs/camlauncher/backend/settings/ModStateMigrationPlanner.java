package org.chs.camlauncher.backend.settings;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 根据历史配置、新状态和磁盘观察结果生成保守的 Mod 状态迁移计划。
 */
final class ModStateMigrationPlanner {
    private ModStateMigrationPlanner() {
    }

    enum DiskState {
        MISSING,
        ENABLED_FILE,
        DISABLED_FILE,
        CONFLICT,
        UNAVAILABLE
    }

    record CandidateDirectories(
            Path sharedModsDirectory,
            Path isolatedModsDirectory
    ) {
        CandidateDirectories {
            sharedModsDirectory = normalizeDirectory(
                    sharedModsDirectory, "sharedModsDirectory");
            isolatedModsDirectory = normalizeDirectory(
                    isolatedModsDirectory, "isolatedModsDirectory");
        }

        List<Path> distinctDirectories() {
            if (sharedModsDirectory.equals(isolatedModsDirectory)) {
                return List.of(sharedModsDirectory);
            }
            return List.of(sharedModsDirectory, isolatedModsDirectory);
        }
    }

    enum PlanStatus {
        READY,
        BLOCKED_LEGACY_PARTIAL,
        BLOCKED_LEGACY_INVALID,
        BLOCKED_CURRENT_INVALID,
        BLOCKED_CURRENT_UNSUPPORTED,
        BLOCKED_HISTORY_INVALID,
        BLOCKED_HISTORY_UNSUPPORTED
    }

    enum Outcome {
        CANDIDATE_ENABLED_FILE,
        CANDIDATE_DISABLED_FILE,
        KEEP_EXPLICIT_ENABLED,
        KEEP_EXPLICIT_DISABLED,
        UNRESOLVED_UNKNOWN_INSTANCE,
        UNRESOLVED_INVALID_NAME,
        UNRESOLVED_MISSING,
        UNRESOLVED_AMBIGUOUS,
        UNRESOLVED_CONFLICT,
        UNRESOLVED_UNAVAILABLE
    }

    record Decision(
            String legacyInstanceKey,
            String legacyFileName,
            Outcome outcome,
            Optional<ModStateKey> target
    ) {
        Decision {
            Objects.requireNonNull(legacyInstanceKey, "legacyInstanceKey");
            Objects.requireNonNull(legacyFileName, "legacyFileName");
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(target, "target");

            boolean targetRequired = switch (outcome) {
                case CANDIDATE_ENABLED_FILE, CANDIDATE_DISABLED_FILE,
                        KEEP_EXPLICIT_ENABLED, KEEP_EXPLICIT_DISABLED -> true;
                case UNRESOLVED_UNKNOWN_INSTANCE, UNRESOLVED_INVALID_NAME,
                        UNRESOLVED_MISSING, UNRESOLVED_AMBIGUOUS,
                        UNRESOLVED_CONFLICT, UNRESOLVED_UNAVAILABLE -> false;
            };
            if (target.isPresent() != targetRequired) {
                throw new IllegalArgumentException(
                        "Decision 的 outcome 与 target 不匹配");
            }
            if (target.isPresent()
                    && !target.get().baseFileName().equals(legacyFileName)) {
                throw new IllegalArgumentException(
                        "Decision 的 target 与历史文件名不一致");
            }
        }

        boolean isCandidate() {
            return outcome == Outcome.CANDIDATE_ENABLED_FILE
                    || outcome == Outcome.CANDIDATE_DISABLED_FILE;
        }

        boolean isUnresolved() {
            return switch (outcome) {
                case UNRESOLVED_UNKNOWN_INSTANCE, UNRESOLVED_INVALID_NAME,
                        UNRESOLVED_MISSING, UNRESOLVED_AMBIGUOUS,
                        UNRESOLVED_CONFLICT, UNRESOLVED_UNAVAILABLE -> true;
                default -> false;
            };
        }

        boolean keepsExplicitState() {
            return outcome == Outcome.KEEP_EXPLICIT_ENABLED
                    || outcome == Outcome.KEEP_EXPLICIT_DISABLED;
        }
    }

    record MigrationPlan(
            PlanStatus status,
            List<Decision> decisions
    ) {
        MigrationPlan {
            Objects.requireNonNull(status, "status");
            decisions = List.copyOf(Objects.requireNonNull(decisions, "decisions"));
            if (status != PlanStatus.READY && !decisions.isEmpty()) {
                throw new IllegalArgumentException(
                        "BLOCKED 状态不能包含迁移决策");
            }
        }

        boolean isBlocked() {
            return status != PlanStatus.READY;
        }

        boolean hasUnresolved() {
            for (Decision decision : decisions) {
                if (decision.isUnresolved()) {
                    return true;
                }
            }
            return false;
        }

        List<Decision> candidates() {
            List<Decision> result = new ArrayList<>();
            for (Decision decision : decisions) {
                if (decision.isCandidate()) {
                    result.add(decision);
                }
            }
            return List.copyOf(result);
        }
    }

    static MigrationPlan plan(
            LegacyModStateCodec.Decoded legacy,
            ModStateSnapshotCodec.Decoded current,
            Map<String, CandidateDirectories> knownInstances,
            Map<ModStateKey, DiskState> observations
    ) {
        Objects.requireNonNull(legacy, "legacy");
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(knownInstances, "knownInstances");
        Objects.requireNonNull(observations, "observations");

        PlanStatus status = resolveStatus(legacy, current);
        if (status != PlanStatus.READY) {
            return new MigrationPlan(status, List.of());
        }

        Map<String, CandidateDirectories> knownCopy = copyKnownInstances(knownInstances);
        Map<ModStateKey, DiskState> observedCopy = copyObservations(observations);

        if (legacy.status() == LegacyModStateCodec.Status.ABSENT) {
            return new MigrationPlan(PlanStatus.READY, List.of());
        }

        ModStateSnapshot currentSnapshot =
                current.status() == ModStateSnapshotCodec.Status.VALID
                        ? current.snapshot().orElseThrow()
                        : ModStateSnapshot.empty();

        List<Decision> decisions = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : legacy.states().entrySet()) {
            String legacyInstanceKey = entry.getKey();
            Set<String> seenFileNames = new HashSet<>();
            for (String legacyFileName : entry.getValue()) {
                if (!seenFileNames.add(legacyFileName)) {
                    continue;
                }
                decisions.add(planDecision(
                        legacyInstanceKey,
                        legacyFileName,
                        currentSnapshot,
                        knownCopy,
                        observedCopy));
            }
        }
        decisions.sort(Comparator
                .comparing(Decision::legacyInstanceKey)
                .thenComparing(Decision::legacyFileName));
        return new MigrationPlan(PlanStatus.READY, decisions);
    }

    static PlanStatus resolveStatus(
            LegacyModStateCodec.Decoded legacy,
            ModStateSnapshotCodec.Decoded current
    ) {
        return switch (current.status()) {
            case UNSUPPORTED_VERSION -> PlanStatus.BLOCKED_CURRENT_UNSUPPORTED;
            case INVALID -> PlanStatus.BLOCKED_CURRENT_INVALID;
            case ABSENT, VALID -> switch (legacy.status()) {
                case INVALID -> PlanStatus.BLOCKED_LEGACY_INVALID;
                case PARTIAL -> PlanStatus.BLOCKED_LEGACY_PARTIAL;
                case ABSENT, VALID -> PlanStatus.READY;
            };
        };
    }

    static PlanStatus resolveStatus(
            LegacyModStateCodec.Decoded legacy,
            ModStateSnapshotCodec.Decoded current,
            ModStateMigrationHistoryCodec.Decoded history
    ) {
        Objects.requireNonNull(legacy, "legacy");
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(history, "history");
        PlanStatus base = resolveStatus(legacy, current);
        if (base != PlanStatus.READY) {
            return base;
        }
        return switch (history.status()) {
            case ABSENT, VALID -> PlanStatus.READY;
            case INVALID -> PlanStatus.BLOCKED_HISTORY_INVALID;
            case UNSUPPORTED_VERSION -> PlanStatus.BLOCKED_HISTORY_UNSUPPORTED;
        };
    }

    private static Map<String, CandidateDirectories> copyKnownInstances(
            Map<String, CandidateDirectories> knownInstances
    ) {
        Map<String, CandidateDirectories> copied = new LinkedHashMap<>();
        for (Map.Entry<String, CandidateDirectories> entry : knownInstances.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "known instance key");
            CandidateDirectories value = Objects.requireNonNull(
                    entry.getValue(), "candidate directories");
            copied.put(key, value);
        }
        return Collections.unmodifiableMap(copied);
    }

    private static Map<ModStateKey, DiskState> copyObservations(
            Map<ModStateKey, DiskState> observations
    ) {
        Map<ModStateKey, DiskState> copied = new LinkedHashMap<>();
        for (Map.Entry<ModStateKey, DiskState> entry : observations.entrySet()) {
            ModStateKey key = Objects.requireNonNull(entry.getKey(), "observation key");
            DiskState value = Objects.requireNonNull(entry.getValue(), "observation state");
            copied.put(key, value);
        }
        return Collections.unmodifiableMap(copied);
    }

    private static Decision planDecision(
            String legacyInstanceKey,
            String legacyFileName,
            ModStateSnapshot currentSnapshot,
            Map<String, CandidateDirectories> knownInstances,
            Map<ModStateKey, DiskState> observations
    ) {
        CandidateDirectories candidates = knownInstances.get(legacyInstanceKey);
        if (candidates == null) {
            return unresolved(
                    legacyInstanceKey, legacyFileName, Outcome.UNRESOLVED_UNKNOWN_INSTANCE);
        }

        List<ModStateKey> candidateKeys = new ArrayList<>();
        for (Path directory : candidates.distinctDirectories()) {
            ModStateKey candidateKey;
            try {
                candidateKey = ModStateKey.of(directory, legacyFileName);
            } catch (IllegalArgumentException e) {
                return unresolved(
                        legacyInstanceKey, legacyFileName, Outcome.UNRESOLVED_INVALID_NAME);
            }
            if (!candidateKey.baseFileName().equals(legacyFileName)) {
                return unresolved(
                        legacyInstanceKey, legacyFileName, Outcome.UNRESOLVED_INVALID_NAME);
            }
            candidateKeys.add(candidateKey);
        }

        boolean anyConflict = false;
        boolean anyUnavailable = false;
        int presentCount = 0;
        ModStateKey uniqueTarget = null;
        DiskState uniqueState = null;
        for (ModStateKey candidateKey : candidateKeys) {
            DiskState diskState = observations.getOrDefault(
                    candidateKey, DiskState.UNAVAILABLE);
            if (diskState == DiskState.CONFLICT) {
                anyConflict = true;
            } else if (diskState == DiskState.UNAVAILABLE) {
                anyUnavailable = true;
            } else if (diskState == DiskState.ENABLED_FILE
                    || diskState == DiskState.DISABLED_FILE) {
                presentCount++;
                uniqueTarget = candidateKey;
                uniqueState = diskState;
            }
        }

        if (anyConflict) {
            return unresolved(
                    legacyInstanceKey, legacyFileName, Outcome.UNRESOLVED_CONFLICT);
        }
        if (anyUnavailable) {
            return unresolved(
                    legacyInstanceKey, legacyFileName, Outcome.UNRESOLVED_UNAVAILABLE);
        }
        if (presentCount == 0) {
            return unresolved(
                    legacyInstanceKey, legacyFileName, Outcome.UNRESOLVED_MISSING);
        }
        if (presentCount > 1) {
            return unresolved(
                    legacyInstanceKey, legacyFileName, Outcome.UNRESOLVED_AMBIGUOUS);
        }

        ModStateKey target = Objects.requireNonNull(uniqueTarget, "uniqueTarget");
        DiskState uniqueDiskState = Objects.requireNonNull(uniqueState, "uniqueState");
        Optional<ModEnabledState> currentState = currentSnapshot.find(target);
        if (currentState.isPresent()) {
            Outcome outcome = currentState.get() == ModEnabledState.ENABLED
                    ? Outcome.KEEP_EXPLICIT_ENABLED
                    : Outcome.KEEP_EXPLICIT_DISABLED;
            return new Decision(
                    legacyInstanceKey,
                    legacyFileName,
                    outcome,
                    Optional.of(target));
        }

        Outcome outcome = uniqueDiskState == DiskState.ENABLED_FILE
                ? Outcome.CANDIDATE_ENABLED_FILE
                : Outcome.CANDIDATE_DISABLED_FILE;
        return new Decision(
                legacyInstanceKey,
                legacyFileName,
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

    private static Path normalizeDirectory(Path directory, String label) {
        Objects.requireNonNull(directory, label);
        if (!directory.isAbsolute()) {
            throw new IllegalArgumentException(label + " 必须是绝对路径");
        }
        Path normalized = directory.normalize();
        String text = normalized.toString();
        Path reparsed = Path.of(text);
        if (!reparsed.isAbsolute()
                || !normalized.equals(reparsed)
                || !reparsed.normalize().toString().equals(text)) {
            throw new IllegalArgumentException(label + " 不能无损编码");
        }
        return normalized;
    }
}
