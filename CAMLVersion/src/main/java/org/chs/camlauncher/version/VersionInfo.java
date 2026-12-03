package org.chs.camlauncher.version;

import java.util.regex.Pattern;

/**
 * 应用内版本号的唯一取值来源。
 *
 * <p>优先级：{@code -Dcaml.version} → 构建期写入的 {@code caml-version.properties} →
 * {@code dev}。取值在类初始化时完成一次，且任何一步失败都只回退、不抛异常：
 * 初始化阶段抛异常会变成难以排查的 {@code NoClassDefFoundError}。</p>
 *
 * <p>本类不依赖日志框架。{@link #source()} 交给 CAMLBackend 在 {@code latest.log} 里记录一次，
 * 否则出现 {@code dev} 时无法区分“构建没注入”和“{@code -D} 写错了”。</p>
 */
public final class VersionInfo {
    /** 未发布构建的版本号。 */
    public static final String FALLBACK_VERSION = "dev";

    /** GitHub 等 API 要求的 User-Agent 前缀。 */
    public static final String USER_AGENT_PREFIX = "CAML/";

    private static final String SYSTEM_PROPERTY = "caml.version";
    private static final Pattern VERSION_PATTERN = Pattern.compile("[0-9]+(\\.[0-9]+)*");
    private static final Resolution RESOLUTION = Resolution.resolve();

    private VersionInfo() {
    }

    /** 当前版本号，例如 {@code 1.2.3} 或 {@code dev}。 */
    public static String version() {
        return RESOLUTION.version();
    }

    /** 对外请求使用的 {@code User-Agent} 值，例如 {@code CAML/1.2.3}。 */
    public static String userAgent() {
        return USER_AGENT_PREFIX + version();
    }

    /** 实际取值的来源，用于在 {@code latest.log} 里排查“为什么显示 dev”。 */
    public static Source source() {
        return RESOLUTION.source();
    }

    /** 版本号来源。 */
    public enum Source {
        /** 来自 {@code -Dcaml.version}，只用于诊断，L1 会据此跳过更新检查。 */
        SYSTEM_PROPERTY("system-property"),
        /** 来自构建期写入的 {@code caml-version.properties}。 */
        BUNDLED("bundled"),
        /** 两级都不可用，回退 {@code dev}。 */
        FALLBACK("fallback");

        private final String logName;

        Source(String logName) {
            this.logName = logName;
        }

        /** 写进 {@code latest.log} 时使用的名字。 */
        public String logName() {
            return logName;
        }
    }

    /** 一次解析的结果。 */
    record Resolution(String version, Source source) {

        static Resolution resolve() {
            String property = readSystemProperty();
            String bundled = BuildProperties.readVersion().orElse(null);
            return of(property, bundled);
        }

        /** 纯函数形式的优先级解析，便于单测。 */
        static Resolution of(String systemProperty, String bundled) {
            String fromProperty = normalize(systemProperty);
            if (fromProperty != null) {
                return new Resolution(fromProperty, Source.SYSTEM_PROPERTY);
            }
            String fromBundled = normalize(bundled);
            if (fromBundled != null) {
                return new Resolution(fromBundled, Source.BUNDLED);
            }
            return new Resolution(FALLBACK_VERSION, Source.FALLBACK);
        }

        /**
         * 归一化一层取值：去空白、去前导 {@code v}、校验格式。
         *
         * @return 合法版本号；空白、非法或不可读时返回 {@code null}，让下一层接手
         */
        static String normalize(String raw) {
            if (raw == null) {
                return null;
            }
            String value = raw.trim();
            if (value.isEmpty()) {
                return null;
            }
            if (value.startsWith("v") || value.startsWith("V")) {
                value = value.substring(1).trim();
            }
            if (value.isEmpty()) {
                return null;
            }
            if (FALLBACK_VERSION.equals(value)) {
                return value;
            }
            return VERSION_PATTERN.matcher(value).matches() ? value : null;
        }

        private static String readSystemProperty() {
            try {
                return System.getProperty(SYSTEM_PROPERTY);
            } catch (RuntimeException e) {
                // SecurityManager 或自定义策略禁止读属性时按“未设置”处理。
                return null;
            }
        }
    }
}
