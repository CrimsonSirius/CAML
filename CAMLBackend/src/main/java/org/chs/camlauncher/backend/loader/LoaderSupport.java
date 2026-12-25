package org.chs.camlauncher.backend.loader;

import org.chs.camlauncher.backend.version.VersionOrder;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 加载器及其配套 API 的最低 Minecraft 版本约束。
 *
 * <p>最低版本依据各加载器的官方文档、下载页和元数据：Fabric 1.14（快照 18w43b）、
 * Fabric API 1.14（快照 18w49a）、Quilt Loader 1.14.4（快照 19w36a）、
 * Quilted Fabric API 1.18.2（快照 22w24a）、Forge 1.1、NeoForge 1.20.1、
 * OptiFine 1.7.2。低于门槛时不发起版本列表请求。</p>
 */
public final class LoaderSupport {
    private static final Pattern LEGACY_SNAPSHOT = Pattern.compile(
            "^(\\d{2}w\\d{2}[a-z])(?:$|[_\\-].*)");
    private static final Pattern RELEASE = Pattern.compile("^\\d+(?:\\.\\d+)*$");
    private static final Pattern LEADING_RELEASE = Pattern.compile(
            "^(\\d+(?:\\.\\d+)+)(?=$|[-_\\s])");

    private static final Rule FABRIC_LOADER =
            new Rule("1.14", "18w43b", true, true);
    private static final Rule FABRIC_API =
            new Rule("1.14", "18w49a", true, true);
    private static final Rule QUILT_LOADER =
            new Rule("1.14.4", "19w36a", true, false);
    private static final Rule QUILT_API =
            new Rule("1.18.2", "22w24a", true, false);
    private static final Rule FORGE =
            new Rule("1.1", null, false, false);
    private static final Rule NEOFORGE =
            new Rule("1.20.1", null, true, false);
    private static final Rule OPTIFINE =
            new Rule("1.7.2", null, false, false);

    private LoaderSupport() {
    }

    public enum Kind {
        FABRIC_LOADER,
        FABRIC_API,
        QUILT_LOADER,
        QUILT_API,
        FORGE,
        NEOFORGE,
        OPTIFINE
    }

    /**
     * 判断给定 Minecraft 版本是否达到该加载器或 API 的最低可用版本。
     */
    public static boolean isSupported(Kind kind, String gameVersion) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(gameVersion, "gameVersion");
        if (gameVersion.isBlank() || isOldVersion(gameVersion)) {
            return false;
        }

        Rule rule = rule(kind);
        Matcher legacySnapshot = LEGACY_SNAPSHOT.matcher(gameVersion);
        if (legacySnapshot.matches()) {
            return rule.minimumLegacySnapshot() != null
                    && compareSnapshots(legacySnapshot.group(1),
                    rule.minimumLegacySnapshot()) >= 0;
        }
        if (RELEASE.matcher(gameVersion).matches()) {
            return VersionOrder.NUMERIC_DOTTED.compare(
                    gameVersion, rule.minimumRelease()) >= 0;
        }
        if (!rule.supportsNonRelease()) {
            return false;
        }

        Matcher leadingRelease = LEADING_RELEASE.matcher(gameVersion);
        if (!leadingRelease.find()) {
            return true;
        }
        int comparison = VersionOrder.NUMERIC_DOTTED.compare(
                leadingRelease.group(1), rule.minimumRelease());
        return comparison > 0
                || comparison == 0 && rule.allowsMinimumPrerelease();
    }

    private static Rule rule(Kind kind) {
        return switch (kind) {
            case FABRIC_LOADER -> FABRIC_LOADER;
            case FABRIC_API -> FABRIC_API;
            case QUILT_LOADER -> QUILT_LOADER;
            case QUILT_API -> QUILT_API;
            case FORGE -> FORGE;
            case NEOFORGE -> NEOFORGE;
            case OPTIFINE -> OPTIFINE;
        };
    }

    private static boolean isOldVersion(String gameVersion) {
        return Character.isLetter(gameVersion.charAt(0));
    }

    private static int compareSnapshots(String left, String right) {
        return left.compareTo(right);
    }

    private record Rule(
            String minimumRelease,
            String minimumLegacySnapshot,
            boolean supportsNonRelease,
            boolean allowsMinimumPrerelease
    ) {
    }
}
