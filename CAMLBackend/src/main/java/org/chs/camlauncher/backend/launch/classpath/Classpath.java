package org.chs.camlauncher.backend.launch.classpath;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 启动 classpath 的不可变值对象。
 */
public record Classpath(List<Path> entries) {
    public Classpath {
        entries = List.copyOf(entries);
    }

    public static Classpath of(List<Path> entries) {
        return new Classpath(entries);
    }

    public String joined() {
        return entries.stream()
                .map(Path::toString)
                .collect(Collectors.joining(File.pathSeparator));
    }
}
