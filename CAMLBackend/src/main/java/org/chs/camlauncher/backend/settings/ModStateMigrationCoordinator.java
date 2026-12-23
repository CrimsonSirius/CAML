package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.settings.ModStateMigrationCollector.KnownInstance;
import org.chs.camlauncher.backend.settings.ModStateMigrationMerger.MergeResult;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Decision;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.MigrationPlan;
import org.chs.camlauncher.backend.settings.ModStateSettingsRepository.CommitResult;
import org.chs.camlauncher.backend.settings.ModStateSettingsRepository.StateInputs;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 协调配置读取、磁盘观察、迁移规划和受保护提交。
 */
final class ModStateMigrationCoordinator {
    private final ModStateSettingsRepository repository;
    private final ModStateMigrationCollector collector;

    ModStateMigrationCoordinator(ModStateSettingsRepository repository) {
        this(repository, new ModStateMigrationCollector());
    }

    ModStateMigrationCoordinator(
            ModStateSettingsRepository repository,
            ModStateMigrationCollector collector
    ) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.collector = Objects.requireNonNull(collector, "collector");
    }

    enum Status {
        BLOCKED,
        WRITTEN,
        UNCHANGED,
        STALE
    }

    record Result(
            Status status,
            MigrationPlan plan,
            Set<ModStateKey> writtenKeys,
            List<Decision> deferred
    ) {
        Result {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(plan, "plan");
            Objects.requireNonNull(writtenKeys, "writtenKeys");
            Objects.requireNonNull(deferred, "deferred");
            Set<ModStateKey> copiedWrittenKeys = new LinkedHashSet<>();
            for (ModStateKey key : writtenKeys) {
                copiedWrittenKeys.add(Objects.requireNonNull(key, "written key"));
            }
            writtenKeys = Collections.unmodifiableSet(copiedWrittenKeys);
            deferred = List.copyOf(deferred);
            switch (status) {
                case BLOCKED -> {
                    if (!plan.isBlocked()) {
                        throw new IllegalArgumentException(
                                "BLOCKED 必须对应被阻止的迁移计划");
                    }
                    if (!writtenKeys.isEmpty()) {
                        throw new IllegalArgumentException(
                                "BLOCKED 不能报告已写入目标");
                    }
                    if (!deferred.isEmpty()) {
                        throw new IllegalArgumentException(
                                "BLOCKED 不能包含暂缓决策");
                    }
                }
                case WRITTEN -> {
                    if (plan.isBlocked()) {
                        throw new IllegalArgumentException(
                                "WRITTEN 不能对应被阻止的迁移计划");
                    }
                    if (writtenKeys.isEmpty()) {
                        throw new IllegalArgumentException(
                                "WRITTEN 必须包含已写入目标");
                    }
                }
                case UNCHANGED, STALE -> {
                    if (plan.isBlocked()) {
                        throw new IllegalArgumentException(
                                "非 BLOCKED 状态不能对应被阻止的迁移计划");
                    }
                    if (!writtenKeys.isEmpty()) {
                        throw new IllegalArgumentException(
                                "未写入状态不能报告已写入目标");
                    }
                }
            }
        }

        boolean hasDeferred() {
            return !deferred.isEmpty();
        }
    }

    Result migrate(List<KnownInstance> instances) throws IOException {
        List<KnownInstance> knownInstances = List.copyOf(
                Objects.requireNonNull(instances, "instances"));
        StateInputs inputs = repository.readStateInputs();
        LegacyModStateCodec.Decoded legacy = inputs.legacy();
        ModStateSnapshotCodec.Decoded current = inputs.current();
        MigrationPlan plan = collector.plan(legacy, current, knownInstances);
        if (plan.isBlocked()) {
            return new Result(Status.BLOCKED, plan, Set.of(), List.of());
        }

        ModStateSnapshot currentSnapshot = switch (current.status()) {
            case VALID -> current.snapshot().orElseThrow();
            case ABSENT -> ModStateSnapshot.empty();
            case INVALID, UNSUPPORTED_VERSION ->
                    throw new IllegalStateException(
                            "迁移计划未阻止非法的新 Mod 状态配置");
        };
        MergeResult merged = ModStateMigrationMerger.merge(currentSnapshot, plan);
        CommitResult commit = repository.commitSnapshotIfUnchanged(
                inputs, merged.snapshot());

        return switch (commit) {
            case WRITTEN -> new Result(
                    Status.WRITTEN, plan, merged.addedKeys(), merged.deferred());
            case UNCHANGED -> new Result(
                    Status.UNCHANGED, plan, Set.of(), merged.deferred());
            case STALE -> new Result(
                    Status.STALE, plan, Set.of(), merged.deferred());
        };
    }
}
