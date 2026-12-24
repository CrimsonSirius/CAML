package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Decision;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.MigrationPlan;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Outcome;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.PlanStatus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 按历史处理凭据过滤旧配置记录，并生成本次迁移新增的凭据。
 */
final class ModStateMigrationHistoryPolicy {
    private ModStateMigrationHistoryPolicy() {
    }

    record PendingLegacy(
            LegacyModStateCodec.Decoded pending,
            List<Decision> invalid
    ) {
        PendingLegacy {
            Objects.requireNonNull(pending, "pending");
            Objects.requireNonNull(invalid, "invalid");
            invalid = List.copyOf(invalid);
            if (pending.status() != LegacyModStateCodec.Status.ABSENT
                    && pending.status() != LegacyModStateCodec.Status.VALID) {
                throw new IllegalArgumentException(
                        "待处理旧配置只能为 ABSENT 或 VALID");
            }
            for (Decision decision : invalid) {
                if (decision.outcome() != Outcome.UNRESOLVED_INVALID_NAME
                        || decision.target().isPresent()) {
                    throw new IllegalArgumentException(
                            "非法历史身份决策必须为 UNRESOLVED_INVALID_NAME 且无目标");
                }
            }
        }
    }

    static PendingLegacy selectPending(
            LegacyModStateCodec.Decoded legacy,
            ModStateMigrationHistory history
    ) {
        Objects.requireNonNull(legacy, "legacy");
        Objects.requireNonNull(history, "history");
        return switch (legacy.status()) {
            case ABSENT -> new PendingLegacy(
                    new LegacyModStateCodec.Decoded(
                            LegacyModStateCodec.Status.ABSENT,
                            Map.of(),
                            List.of()),
                    List.of());
            case VALID -> selectValid(legacy, history);
            case PARTIAL, INVALID -> throw new IllegalArgumentException(
                    "旧配置状态为 " + legacy.status() + "，不能过滤历史记录");
        };
    }

    private static PendingLegacy selectValid(
            LegacyModStateCodec.Decoded legacy,
            ModStateMigrationHistory history
    ) {
        Map<String, List<String>> pendingStates = new LinkedHashMap<>();
        List<Decision> invalid = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : legacy.states().entrySet()) {
            String legacyInstanceKey = entry.getKey();
            Set<String> seenFileNames = new LinkedHashSet<>();
            List<String> pendingFileNames = new ArrayList<>();
            for (String legacyFileName : entry.getValue()) {
                if (!seenFileNames.add(legacyFileName)) {
                    continue;
                }
                LegacyModEntryKey key;
                try {
                    key = new LegacyModEntryKey(
                            legacyInstanceKey, legacyFileName);
                } catch (IllegalArgumentException e) {
                    invalid.add(new Decision(
                            legacyInstanceKey,
                            legacyFileName,
                            Outcome.UNRESOLVED_INVALID_NAME,
                            Optional.empty()));
                    continue;
                }
                if (history.contains(key)) {
                    continue;
                }
                pendingFileNames.add(legacyFileName);
            }
            if (!pendingFileNames.isEmpty()) {
                pendingStates.put(
                        legacyInstanceKey, List.copyOf(pendingFileNames));
            }
        }
        return new PendingLegacy(
                new LegacyModStateCodec.Decoded(
                        LegacyModStateCodec.Status.VALID,
                        pendingStates,
                        List.of()),
                invalid);
    }

    static MigrationPlan includeInvalid(
            MigrationPlan plan,
            List<Decision> invalid
    ) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(invalid, "invalid");
        if (plan.isBlocked()) {
            throw new IllegalArgumentException("不能向 BLOCKED 计划补充决策");
        }
        for (Decision decision : invalid) {
            if (decision.outcome() != Outcome.UNRESOLVED_INVALID_NAME
                    || decision.target().isPresent()) {
                throw new IllegalArgumentException(
                        "补充决策必须为 UNRESOLVED_INVALID_NAME 且无目标");
            }
        }
        if (invalid.isEmpty()) {
            return plan;
        }
        Set<Decision> merged = new LinkedHashSet<>(plan.decisions());
        merged.addAll(invalid);
        List<Decision> sorted = new ArrayList<>(merged);
        sorted.sort(Comparator
                .comparing(Decision::legacyInstanceKey)
                .thenComparing(Decision::legacyFileName));
        return new MigrationPlan(PlanStatus.READY, sorted);
    }

    static ModStateMigrationHistory additionsFor(MigrationPlan plan) {
        Objects.requireNonNull(plan, "plan");
        if (plan.isBlocked()) {
            throw new IllegalArgumentException("不能为 BLOCKED 计划生成历史凭据");
        }
        Set<LegacyModEntryKey> processed = new LinkedHashSet<>();
        for (Decision decision : plan.decisions()) {
            switch (decision.outcome()) {
                case CANDIDATE_DISABLED_FILE,
                     KEEP_EXPLICIT_ENABLED,
                     KEEP_EXPLICIT_DISABLED ->
                        processed.add(new LegacyModEntryKey(
                                decision.legacyInstanceKey(),
                                decision.legacyFileName()));
                case CANDIDATE_ENABLED_FILE,
                     UNRESOLVED_UNKNOWN_INSTANCE,
                     UNRESOLVED_INVALID_NAME,
                     UNRESOLVED_MISSING,
                     UNRESOLVED_AMBIGUOUS,
                     UNRESOLVED_CONFLICT,
                     UNRESOLVED_UNAVAILABLE -> {
                }
            }
        }
        return ModStateMigrationHistory.of(processed);
    }
}
