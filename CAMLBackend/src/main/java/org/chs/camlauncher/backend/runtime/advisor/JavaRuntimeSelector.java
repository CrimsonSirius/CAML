package org.chs.camlauncher.backend.runtime.advisor;

import org.chs.camlauncher.backend.runtime.model.JavaRequirement;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;

import java.util.Collection;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;

/**
 * Java 运行时选择的统一排序规则。
 */
public final class JavaRuntimeSelector {
    private JavaRuntimeSelector() {
    }

    public static Optional<JavaRuntime> selectBest(
            Collection<JavaRuntime> runtimes,
            JavaRequirement requirement,
            JavaVersionAdvisor.Assessment assessment
    ) {
        Objects.requireNonNull(runtimes, "runtimes");
        Objects.requireNonNull(requirement, "requirement");
        Objects.requireNonNull(assessment, "assessment");

        return runtimes.stream()
                .filter(runtime -> platformMatches(runtime, requirement))
                .min(Comparator
                        .comparingInt((JavaRuntime runtime) -> score(runtime, assessment))
                        .thenComparing(runtime -> runtime.jdk() ? 0 : 1)
                        .thenComparing(runtime -> runtime.executable().toString()));
    }

    public static Optional<JavaRuntime> selectSuitable(
            Collection<JavaRuntime> runtimes,
            JavaRequirement requirement
    ) {
        Objects.requireNonNull(runtimes, "runtimes");
        Objects.requireNonNull(requirement, "requirement");

        return runtimes.stream()
                .filter(requirement::isSatisfiedBy)
                .min(Comparator
                        .comparingInt((JavaRuntime runtime) ->
                                runtime.majorVersion() == requirement.majorVersion() ? 0 : 1)
                        .thenComparingInt(runtime ->
                                Math.abs(runtime.majorVersion() - requirement.majorVersion()))
                        .thenComparing(runtime -> runtime.jdk() ? 0 : 1)
                        .thenComparing(runtime -> runtime.executable().toString()));
    }

    public static Optional<JavaRuntime> selectClosest(
            Collection<JavaRuntime> runtimes,
            JavaRequirement requirement
    ) {
        Objects.requireNonNull(runtimes, "runtimes");
        Objects.requireNonNull(requirement, "requirement");

        return runtimes.stream()
                .filter(runtime -> runtime.architecture().equals(requirement.architecture()))
                .filter(runtime -> requirement.bits() <= 0 || runtime.bits() == requirement.bits())
                .min(Comparator
                        .comparingInt((JavaRuntime runtime) ->
                                Math.abs(runtime.majorVersion() - requirement.majorVersion()))
                        .thenComparing(Comparator.comparingInt(JavaRuntime::majorVersion).reversed())
                        .thenComparing(runtime -> runtime.jdk() ? 0 : 1)
                        .thenComparing(runtime -> runtime.executable().toString()));
    }

    private static boolean platformMatches(JavaRuntime runtime, JavaRequirement requirement) {
        return runtime.architecture().equals(requirement.architecture())
                && (requirement.bits() <= 0 || runtime.bits() == requirement.bits());
    }

    private static int score(JavaRuntime runtime, JavaVersionAdvisor.Assessment assessment) {
        int major = runtime.majorVersion();
        int score = Math.abs(major - assessment.recommendedMajorVersion()) * 10;
        if (major < assessment.minimumMajorVersion()) {
            score += (assessment.minimumMajorVersion() - major) * 100;
        }
        if (assessment.maximumMajorVersion() != null
                && major > assessment.maximumMajorVersion()) {
            score += (major - assessment.maximumMajorVersion()) * 100;
        }
        return score;
    }
}
