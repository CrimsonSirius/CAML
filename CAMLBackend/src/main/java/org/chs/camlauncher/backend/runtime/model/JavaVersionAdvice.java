package org.chs.camlauncher.backend.runtime.model;

import java.util.List;
import java.util.Objects;

/**
 * 一条 Java 版本建议；只用于提示，不参与启动或安装的硬性拒绝。
 */
public record JavaVersionAdvice(String code, List<Object> args) {
    public JavaVersionAdvice {
        Objects.requireNonNull(code, "code");
        args = args == null ? List.of() : List.copyOf(args);
    }

    public static JavaVersionAdvice of(String code, Object... args) {
        return new JavaVersionAdvice(code, List.of(args));
    }
}
