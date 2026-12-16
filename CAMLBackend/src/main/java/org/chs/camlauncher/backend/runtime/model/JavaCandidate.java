package org.chs.camlauncher.backend.runtime.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 设置页展示的一个 Java 运行时候选。
 */
public record JavaCandidate(
        JavaRuntime runtime,
        boolean manual,
        boolean available,
        boolean disabled
) {
    public JavaCandidate {
        Objects.requireNonNull(runtime, "runtime");
    }

    public JavaCandidate(
            Path executable,
            String version,
            int majorVersion,
            String vendor,
            String architecture,
            int bits,
            boolean jdk,
            boolean manual,
            boolean available,
            boolean disabled
    ) {
        this(new JavaRuntime(
                executable,
                version == null ? "" : version,
                majorVersion,
                vendor == null ? "" : vendor,
                architecture == null ? "" : architecture,
                bits,
                jdk
        ), manual, available, disabled);
    }

    public static JavaCandidate from(JavaRuntime runtime, boolean manual) {
        return from(runtime, manual, false);
    }

    public static JavaCandidate from(JavaRuntime runtime, boolean manual, boolean disabled) {
        return new JavaCandidate(runtime, manual, true, disabled);
    }

    public static JavaCandidate unavailable(Path executable, boolean manual) {
        return unavailable(executable, manual, false);
    }

    public static JavaCandidate unavailable(Path executable, boolean manual, boolean disabled) {
        return new JavaCandidate(
                new JavaRuntime(executable, "", 0, "", "", 0, false),
                manual,
                false,
                disabled
        );
    }

    public JavaCandidate withManual(boolean value) {
        return new JavaCandidate(runtime, value, available, disabled);
    }

    public JavaCandidate withDisabled(boolean value) {
        return new JavaCandidate(runtime, manual, available, value);
    }

    public Path executable() {
        return runtime.executable();
    }

    public String version() {
        return runtime.version();
    }

    public int majorVersion() {
        return runtime.majorVersion();
    }

    public String vendor() {
        return runtime.vendor();
    }

    public String architecture() {
        return runtime.architecture();
    }

    public int bits() {
        return runtime.bits();
    }

    public boolean jdk() {
        return runtime.jdk();
    }
}
