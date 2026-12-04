package org.chs.camlauncher.backend.launch.process;

import java.util.List;
import java.util.Objects;

/**
 * 一条崩溃分析结论；code 由前端通过 LanguageService 本地化。
 */
public record CrashFinding(String code, List<Object> args) {
    public CrashFinding {
        Objects.requireNonNull(code, "code");
        args = args == null ? List.of() : List.copyOf(args);
    }

    public static CrashFinding of(String code, Object... args) {
        return new CrashFinding(code, List.of(args));
    }
}
