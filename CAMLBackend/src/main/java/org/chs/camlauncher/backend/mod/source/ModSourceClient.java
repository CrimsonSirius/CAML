package org.chs.camlauncher.backend.mod.source;

import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModLoader;
import org.chs.camlauncher.backend.mod.model.ModProjectDetail;
import org.chs.camlauncher.backend.mod.model.ModSearchPage;
import org.chs.camlauncher.backend.mod.model.ModSearchQuery;
import org.chs.camlauncher.backend.mod.model.ModSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Modrinth 与 CurseForge 的统一下载源接口。
 */
public interface ModSourceClient {
    ModSource source();

    default boolean available() {
        return true;
    }

    default Map<String, String> downloadHeaders() {
        return Map.of();
    }

    default ModSearchPage search(ModSearchQuery query) throws IOException, InterruptedException {
        int limit = Math.max(1, Math.min(50, query.pageSize()));
        int offset = Math.max(0, query.pageIndex()) * limit;
        return search(query, offset, limit);
    }

    ModSearchPage search(ModSearchQuery query, int offset, int limit)
            throws IOException, InterruptedException;

    ModProjectDetail project(String projectId) throws IOException, InterruptedException;

    /**
     * 为本地文件查找兼容的最新版本；各来源自行决定指纹算法和批量接口。
     */
    Map<Path, ModFile> resolveUpdates(List<Path> files, String gameVersion, ModLoader loader)
            throws IOException, InterruptedException;
}
