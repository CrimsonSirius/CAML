package org.chs.camlauncher.backend.runtime.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 设置页展示的一个 Java 运行时候选。
 */
public record JavaCandidate(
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
    public JavaCandidate {
        Objects.requireNonNull(executable, "executable");
        version = version == null ? "" : version;
        vendor = vendor == null ? "" : vendor;
        architecture = architecture == null ? "" : architecture;
    }

    public static JavaCandidate from(JavaRuntime runtime, boolean manual) {
        return from(runtime, manual, false);
    }

    public static JavaCandidate from(JavaRuntime runtime, boolean manual, boolean disabled) {
        return new JavaCandidate(
                runtime.executable(),
                runtime.version(),
                runtime.majorVersion(),
                runtime.vendor(),
                runtime.architecture(),
                runtime.bits(),
                runtime.jdk(),
                manual,
                true,
                disabled
        );
    }

    public static JavaCandidate unavailable(Path executable, boolean manual) {
        return unavailable(executable, manual, false);
    }

    public static JavaCandidate unavailable(Path executable, boolean manual, boolean disabled) {
        return new JavaCandidate(executable, "", 0, "", "", 0, false, manual, false, disabled);
    }

    public JavaCandidate withManual(boolean value) {
        return new JavaCandidate(
                executable, version, majorVersion, vendor, architecture, bits, jdk, value, available,
                disabled);
    }

    public JavaCandidate withDisabled(boolean value) {
        return new JavaCandidate(
                executable, version, majorVersion, vendor, architecture, bits, jdk, manual,
                available, value);
    }
}
