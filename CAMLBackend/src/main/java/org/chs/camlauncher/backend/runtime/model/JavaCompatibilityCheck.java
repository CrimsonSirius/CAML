package org.chs.camlauncher.backend.runtime.model;

import java.nio.file.Path;
import java.util.List;

/**
 * 启动前 Java 兼容性检查结果。
 */
public record JavaCompatibilityCheck(
        int requiredMajorVersion,
        JavaRuntime runtime,
        boolean compatible,
        List<JavaVersionAdvice> advice
) {
    public JavaCompatibilityCheck {
        advice = advice == null ? List.of() : List.copyOf(advice);
    }

    public JavaCompatibilityCheck(
            int requiredMajorVersion,
            int selectedMajorVersion,
            Path selectedJava,
            boolean compatible,
            List<JavaVersionAdvice> advice
    ) {
        this(
                requiredMajorVersion,
                selectedJava == null
                        ? null
                        : new JavaRuntime(selectedJava, "", selectedMajorVersion, "", "", 0, false),
                compatible,
                advice
        );
    }

    public int selectedMajorVersion() {
        return runtime == null ? 0 : runtime.majorVersion();
    }

    public Path selectedJava() {
        return runtime == null ? null : runtime.executable();
    }

    public boolean hasJava() {
        return runtime != null && runtime.majorVersion() > 0;
    }
}
