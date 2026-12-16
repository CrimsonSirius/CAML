package org.chs.camlauncher.backend.launch;

import org.chs.camlauncher.backend.metadata.model.Library;

import java.util.Locale;

/**
 * 启动阶段对版本库条目的统一分类。
 */
public final class LibraryClassifier {
    private LibraryClassifier() {
    }

    public static boolean isNativeOnly(Library library) {
        String[] parts = library.name().split(":");
        if (parts.length < 4) {
            return false;
        }
        String classifier = parts[3].toLowerCase(Locale.ROOT);
        return classifier.startsWith("natives-") || classifier.contains("-natives-");
    }
}
