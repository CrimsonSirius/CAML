package org.chs.camlauncher.backend.runtime.model;

import java.nio.file.Path;
import java.util.List;

/**
 * 启动前 Java 兼容性检查结果。
 */
public record JavaCompatibilityCheck(
        int requiredMajorVersion,
        int selectedMajorVersion,
        Path selectedJava,
        boolean compatible,
        List<JavaVersionAdvice> advice
) {
    public JavaCompatibilityCheck {
        advice = advice == null ? List.of() : List.copyOf(advice);
    }

    public boolean hasJava() {
        return selectedJava != null && selectedMajorVersion > 0;
    }
}
