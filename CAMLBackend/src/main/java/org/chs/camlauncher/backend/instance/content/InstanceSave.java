package org.chs.camlauncher.backend.instance.content;

/**
 * 实例 saves 目录中的一个存档。
 *
 * @param folderName  存档目录名
 * @param displayName 优先读取 levelname.txt；缺失时等于目录名
 */
public record InstanceSave(String folderName, String displayName) {
    public InstanceSave {
        folderName = folderName == null ? "" : folderName;
        displayName = displayName == null || displayName.isBlank() ? folderName : displayName;
    }
}
