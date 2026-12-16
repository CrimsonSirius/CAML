package org.chs.camlauncher.front.view.common;

import org.chs.camlauncher.backend.version.VersionOrder;

import java.util.Comparator;

/**
 * 按数字段比较 Minecraft 游戏版本，避免字符串排序把 1.9 排到 1.10 前面。
 */
public final class MinecraftVersionComparator {
    public static final Comparator<String> NEWEST_FIRST = VersionOrder.SEMVER.reversed();
    public static final Comparator<String> GROUP_NEWEST_FIRST =
            (left, right) -> compareGroupKey(right, left);

    private MinecraftVersionComparator() {
    }

    public static int compare(String left, String right) {
        return VersionOrder.SEMVER.compare(left, right);
    }

    public static int compareGroupKey(String left, String right) {
        int leftSpace = left.indexOf(' ');
        int rightSpace = right.indexOf(' ');
        String leftVersion = leftSpace < 0 ? left : left.substring(0, leftSpace);
        String rightVersion = rightSpace < 0 ? right : right.substring(0, rightSpace);
        int result = compare(leftVersion, rightVersion);
        if (result != 0) {
            return result;
        }
        String leftLoader = leftSpace < 0 ? "" : left.substring(leftSpace + 1);
        String rightLoader = rightSpace < 0 ? "" : right.substring(rightSpace + 1);
        return leftLoader.compareToIgnoreCase(rightLoader);
    }
}
