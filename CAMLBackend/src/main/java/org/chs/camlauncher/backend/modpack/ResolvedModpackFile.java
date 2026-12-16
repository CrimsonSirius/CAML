package org.chs.camlauncher.backend.modpack;

import org.chs.camlauncher.backend.download.DownloadIntegrity;
import org.chs.camlauncher.backend.download.model.DownloadItem;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 已解析好的整合包文件下载计划，Modrinth 与 CurseForge 共用。
 */
record ResolvedModpackFile(
        Path destination,
        String displayName,
        List<URI> downloadUris,
        DownloadIntegrity integrity,
        long size,
        Map<String, String> headers
) {
    ResolvedModpackFile {
        downloadUris = List.copyOf(downloadUris);
        headers = Map.copyOf(headers);
    }

    DownloadItem downloadItem() {
        return integrity.downloadItem(displayName, downloadUris, destination, size, headers);
    }
}
