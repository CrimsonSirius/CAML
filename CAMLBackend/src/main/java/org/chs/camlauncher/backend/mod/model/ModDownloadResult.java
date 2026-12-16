package org.chs.camlauncher.backend.mod.model;

import java.nio.file.Path;

/**
 * 内容下载/安装结果：区分直接下载的文件与已经落成目录的内容。
 */
public sealed interface ModDownloadResult permits DownloadedFile, InstalledContent {
    Path path();

    ModFile file();
}
