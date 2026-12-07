package org.chs.camlauncher.backend.runtime.advisor;

import org.chs.camlauncher.backend.metadata.model.Library;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.metadata.rule.RuleEvaluator;
import org.chs.camlauncher.backend.runtime.model.JavaRequirement;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.chs.camlauncher.backend.runtime.model.JavaRuntimeParser;
import org.chs.camlauncher.backend.runtime.model.JavaVersionAdvice;

import java.util.*;

/**
 * 根据游戏版本、版本 JSON 和加载器给出 Java 版本建议。
 *
 * <p>这里刻意不提供 mandatory/强制概念：所有规则都只是建议。调用方可以据此排序或展示警告，
 * 但即使运行时不在推荐范围内，也应继续尝试启动或安装。</p>
 */
public final class JavaVersionAdvisor {
    private static final String LAUNCH_WRAPPER_MAIN = "net.minecraft.launchwrapper.Launch";

    private JavaVersionAdvisor() {
    }

    public static Assessment assess(VersionInfo manifest) {
        Objects.requireNonNull(manifest, "manifest");
        Integer manifestJava = manifest.javaVersion() == null
                ? null
                : manifest.javaVersion().majorVersion();
        return assess(
                gameVersion(manifest),
                isForge(manifest),
                manifestJava,
                LAUNCH_WRAPPER_MAIN.equals(manifest.mainClass())
        );
    }

    /**
     * 安装前只有游戏版本和 loader 信息时使用。
     */
    public static Assessment assess(String gameVersion, boolean forgeLike) {
        return assess(
                gameVersion,
                forgeLike,
                null,
                forgeLike && compareGameVersion(gameVersion, "1.12.999") <= 0
        );
    }

    private static Assessment assess(String gameVersion, boolean forgeLike,
                                     Integer manifestJava, boolean launchWrapper) {
        int manifestMinimum = manifestJava != null
                ? manifestJava
                : minimumForGame(gameVersion);
        int recommended = manifestMinimum;
        Integer maximum = null;
        boolean forgeRecommendation = false;

        if (forgeLike) {
            recommended = recommendForForge(gameVersion);
            // Forge/NeoForge 的推荐主版本也是该组合的软下限，但仍然只产生建议。
            manifestMinimum = recommended;
            forgeRecommendation = true;
        }

        boolean launchWrapperLimit = launchWrapper
                && compareGameVersion(gameVersion, "1.12.999") <= 0;
        boolean legacyLinuxLimit = isLegacyLinux(gameVersion);
        if (launchWrapperLimit || legacyLinuxLimit) {
            maximum = 8;
        }

        return new Assessment(
                recommended,
                manifestMinimum,
                maximum,
                forgeRecommendation,
                launchWrapperLimit,
                legacyLinuxLimit
        );
    }

    public static List<JavaVersionAdvice> evaluate(
            VersionInfo manifest,
            Assessment assessment,
            JavaRuntime runtime
    ) {
        return evaluate(assessment, runtime);
    }

    public static List<JavaVersionAdvice> evaluate(Assessment assessment,
                                                   JavaRuntime runtime) {
        Objects.requireNonNull(assessment, "assessment");
        Objects.requireNonNull(runtime, "runtime");

        List<JavaVersionAdvice> advice = new ArrayList<>();
        int major = runtime.majorVersion();
        if (major < assessment.minimumMajorVersion()) {
            advice.add(JavaVersionAdvice.of(
                    "launch.javaAdvice.minimum", assessment.minimumMajorVersion()));
        }
        if (assessment.maximumMajorVersion() != null
                && major > assessment.maximumMajorVersion()) {
            if (assessment.launchWrapperLimit()) {
                advice.add(JavaVersionAdvice.of("launch.javaAdvice.launchWrapper"));
            } else if (assessment.legacyLinuxLimit()) {
                advice.add(JavaVersionAdvice.of("launch.javaAdvice.linuxLegacy"));
            } else {
                advice.add(JavaVersionAdvice.of(
                        "launch.javaAdvice.maximum", assessment.maximumMajorVersion()));
            }
        }
        if (assessment.forgeRecommendation()
                && major != assessment.recommendedMajorVersion()) {
            advice.add(JavaVersionAdvice.of(
                    "launch.javaAdvice.modded", assessment.recommendedMajorVersion()));
        } else if (!assessment.forgeRecommendation()
                && assessment.maximumMajorVersion() == null
                && major > assessment.recommendedMajorVersion()) {
            advice.add(JavaVersionAdvice.of(
                    "launch.javaAdvice.newer", assessment.recommendedMajorVersion()));
        }
        return List.copyOf(advice);
    }

    public static JavaRequirement requirementFor(Assessment assessment) {
        Objects.requireNonNull(assessment, "assessment");
        return new JavaRequirement(
                Math.max(1, assessment.recommendedMajorVersion()),
                RuleEvaluator.currentOsArch(),
                JavaRuntimeParser.parseBits(
                        System.getProperty("sun.arch.data.model"),
                        RuleEvaluator.currentOsArch()
                )
        );
    }

    /**
     * 在平台匹配的 Java 中选出最接近建议范围的运行时。
     *
     * <p>返回空只表示没有可执行文件或没有平台匹配项，不表示版本“不合格”。</p>
     */
    public static Optional<JavaRuntime> selectBest(
            Collection<JavaRuntime> runtimes,
            JavaRequirement requirement,
            Assessment assessment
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

    private static boolean platformMatches(JavaRuntime runtime, JavaRequirement requirement) {
        return runtime.architecture().equals(requirement.architecture())
                && (requirement.bits() <= 0 || runtime.bits() == requirement.bits());
    }

    private static int score(JavaRuntime runtime, Assessment assessment) {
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

    private static boolean isForge(VersionInfo manifest) {
        for (Library library : manifest.libraries()) {
            String name = library.name();
            if (name == null) {
                continue;
            }
            String value = name.toLowerCase(Locale.ROOT);
            if (value.contains("minecraftforge") || value.contains("neoforge")) {
                return true;
            }
        }
        String mainClass = manifest.mainClass() == null
                ? ""
                : manifest.mainClass().toLowerCase(Locale.ROOT);
        return mainClass.contains("minecraftforge") || mainClass.contains("neoforge");
    }

    private static int recommendForForge(String gameVersion) {
        if (compareGameVersion(gameVersion, "1.7.2") <= 0) {
            return 7;
        }
        if (compareGameVersion(gameVersion, "1.16.999") <= 0) {
            return 8;
        }
        if (compareGameVersion(gameVersion, "1.17.999") <= 0) {
            return 16;
        }
        if (compareGameVersion(gameVersion, "1.20.4") <= 0) {
            return 17;
        }
        return 21;
    }

    private static int minimumForGame(String gameVersion) {
        if (compareGameVersion(gameVersion, "26.1") >= 0) {
            return 25;
        }
        if (compareGameVersion(gameVersion, "1.20.5") >= 0) {
            return 21;
        }
        if (compareGameVersion(gameVersion, "1.18") >= 0) {
            return 17;
        }
        if (compareGameVersion(gameVersion, "1.17") >= 0) {
            return 16;
        }
        return 8;
    }

    private static boolean isLegacyLinux(String gameVersion) {
        return "linux".equals(RuleEvaluator.currentOsName())
                && "x86_64".equals(RuleEvaluator.currentOsArch())
                && compareGameVersion(gameVersion, "1.12.999") <= 0;
    }

    private static String gameVersion(VersionInfo manifest) {
        return manifest.jar() == null || manifest.jar().isBlank()
                ? manifest.id()
                : manifest.jar();
    }

    private static int compareGameVersion(String left, String right) {
        List<Integer> leftParts = numericParts(left);
        List<Integer> rightParts = numericParts(right);
        int size = Math.max(leftParts.size(), rightParts.size());
        for (int index = 0; index < size; index++) {
            int leftPart = index < leftParts.size() ? leftParts.get(index) : 0;
            int rightPart = index < rightParts.size() ? rightParts.get(index) : 0;
            int result = Integer.compare(leftPart, rightPart);
            if (result != 0) {
                return result;
            }
        }
        return left.compareToIgnoreCase(right);
    }

    private static List<Integer> numericParts(String version) {
        List<Integer> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int index = 0; index <= version.length(); index++) {
            char character = index == version.length() ? '.' : version.charAt(index);
            if (Character.isDigit(character)) {
                current.append(character);
            } else if (!current.isEmpty()) {
                try {
                    parts.add(Integer.parseInt(current.toString()));
                } catch (NumberFormatException ignored) {
                    parts.add(Integer.MAX_VALUE);
                }
                current.setLength(0);
            }
        }
        return parts;
    }

    /**
     * 推荐范围及建议来源；范围边界均只是建议。
     */
    public record Assessment(
            int recommendedMajorVersion,
            int minimumMajorVersion,
            Integer maximumMajorVersion,
            boolean forgeRecommendation,
            boolean launchWrapperLimit,
            boolean legacyLinuxLimit
    ) {
    }
}
