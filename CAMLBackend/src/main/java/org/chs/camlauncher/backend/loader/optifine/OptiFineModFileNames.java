package org.chs.camlauncher.backend.loader.optifine;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 识别共享 mods 中的 OptiFine 文件名。
 *
 * <p>支持官方正式版（{@code OptiFine_<game>_<type>_<patch>.jar}）、官方预览版
 * （{@code preview_OptiFine_...}）和安装器生成的 Maven 格式
 * （{@code OptiFine-<game>_<type>_<patch>.jar}）。带 {@code .disabled} 后缀的文件会被识别，
 * 但视为未启用，不作为冲突阻止新安装。</p>
 */
final class OptiFineModFileNames {
    enum Kind {
        NONE,
        OFFICIAL,
        PREVIEW,
        MAVEN
    }

    record Match(Kind kind, boolean disabled) {
        private static final Match NONE = new Match(Kind.NONE, false);

        boolean recognized() {
            return kind != Kind.NONE;
        }

        boolean active() {
            return kind != Kind.NONE && !disabled;
        }
    }

    private static final String DISABLED_SUFFIX = ".disabled";
    private static final String JAR_SUFFIX = ".jar";
    private static final String PREVIEW_PREFIX = "preview_optifine_";
    private static final String OFFICIAL_PREFIX = "optifine_";
    private static final String MAVEN_PREFIX = "optifine-";
    private static final Pattern VERSIONED_NAME = Pattern.compile(
            "[0-9]+(?:\\.[0-9]+)+_[a-z0-9]+(?:_[a-z0-9]+)+",
            Pattern.CASE_INSENSITIVE);

    private OptiFineModFileNames() {
    }

    static Match match(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return Match.NONE;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        boolean disabled = lower.endsWith(JAR_SUFFIX + DISABLED_SUFFIX);
        if (disabled) {
            lower = lower.substring(0, lower.length() - DISABLED_SUFFIX.length());
        }
        if (!lower.endsWith(JAR_SUFFIX)) {
            return Match.NONE;
        }
        String stem = lower.substring(0, lower.length() - JAR_SUFFIX.length());
        Kind kind;
        String remainder;
        if (stem.startsWith(PREVIEW_PREFIX)) {
            kind = Kind.PREVIEW;
            remainder = stem.substring(PREVIEW_PREFIX.length());
        } else if (stem.startsWith(OFFICIAL_PREFIX)) {
            kind = Kind.OFFICIAL;
            remainder = stem.substring(OFFICIAL_PREFIX.length());
        } else if (stem.startsWith(MAVEN_PREFIX)) {
            kind = Kind.MAVEN;
            remainder = stem.substring(MAVEN_PREFIX.length());
        } else {
            return Match.NONE;
        }
        if (!VERSIONED_NAME.matcher(remainder).matches()) {
            return Match.NONE;
        }
        return new Match(kind, disabled);
    }

    static boolean isActiveOptiFineMod(String fileName) {
        return match(fileName).active();
    }
}
