package org.chs.camlauncher.version.update;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 更新检查失败，携带后端可转换为稳定错误码的 code 与参数。
 */
public final class VersionUpdateException extends IOException {
    private final String code;
    private final List<String> args;

    public VersionUpdateException(String code, Object... args) {
        super(Objects.requireNonNull(code, "code"));
        this.code = code;
        this.args = toArgs(args);
    }

    public VersionUpdateException(String code, Throwable cause, Object... args) {
        super(Objects.requireNonNull(code, "code"), cause);
        this.code = code;
        this.args = toArgs(args);
    }

    public String code() {
        return code;
    }

    public List<String> args() {
        return args;
    }

    private static List<String> toArgs(Object[] args) {
        return args == null
                ? List.of()
                : Arrays.stream(args).map(String::valueOf).toList();
    }
}
