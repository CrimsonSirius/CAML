package org.chs.camlauncher.backend.launch.command;

import java.util.ArrayList;
import java.util.List;

/**
 * JVM classpath 选项的统一识别与移除。
 */
public final class ClasspathOptions {
    private ClasspathOptions() {
    }

    public static boolean isClasspathOption(String argument) {
        return isSeparateClasspathOption(argument) || isInlineClasspathOption(argument);
    }

    static boolean isSeparateClasspathOption(String argument) {
        return "-cp".equals(argument)
                || "-classpath".equals(argument)
                || "--class-path".equals(argument);
    }

    static boolean isInlineClasspathOption(String argument) {
        return argument.startsWith("-cp=")
                || argument.startsWith("-classpath=")
                || argument.startsWith("--class-path=");
    }

    public static List<String> withoutClasspathOptions(List<String> jvmArguments) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < jvmArguments.size(); i++) {
            String argument = jvmArguments.get(i);
            if (isSeparateClasspathOption(argument)) {
                // 分离写法：-cp value / -classpath value
                i++;
                continue;
            }
            if (isInlineClasspathOption(argument)) {
                // 合并写法：-cp=value / --class-path=value，同样必须移除，
                // 否则原 classpath 会和 manifest jar 同时生效。
                continue;
            }
            result.add(argument);
        }
        return result;
    }
}
