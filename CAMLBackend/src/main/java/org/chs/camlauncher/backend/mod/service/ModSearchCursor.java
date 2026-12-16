package org.chs.camlauncher.backend.mod.service;

import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.mod.model.ModSearchQuery;

import java.nio.charset.StandardCharsets;

/**
 * 双来源合并搜索的游标：记录每个来源已消费的条数，并绑定查询条件防止串页。
 */
final class ModSearchCursor {
    static final ModSearchCursor START = new ModSearchCursor(0, 0);

    private final int modrinthOffset;
    private final int curseForgeOffset;

    ModSearchCursor(int modrinthOffset, int curseForgeOffset) {
        this.modrinthOffset = Math.max(0, modrinthOffset);
        this.curseForgeOffset = Math.max(0, curseForgeOffset);
    }

    static ModSearchCursor decode(ModSearchQuery query) {
        String token = query.cursor();
        if (token == null || token.isBlank()) {
            return START;
        }
        String[] parts = token.split(":", -1);
        if (parts.length != 3 || !parts[0].equals(queryKey(query))) {
            return START;
        }
        try {
            int modrinth = Integer.parseInt(parts[1]);
            int curseForge = Integer.parseInt(parts[2]);
            return modrinth < 0 || curseForge < 0
                    ? START
                    : new ModSearchCursor(modrinth, curseForge);
        } catch (NumberFormatException e) {
            return START;
        }
    }

    String encode(ModSearchQuery query) {
        return queryKey(query) + ":" + modrinthOffset + ":" + curseForgeOffset;
    }

    int modrinthOffset() {
        return modrinthOffset;
    }

    int curseForgeOffset() {
        return curseForgeOffset;
    }

    private static String queryKey(ModSearchQuery query) {
        String raw = String.join("\u0000",
                query.text() == null ? "" : query.text(),
                String.valueOf(query.source()),
                query.gameVersion() == null ? "" : query.gameVersion(),
                query.loader() == null ? "" : query.loader().name(),
                query.type().name());
        return HashVerifier.sha1(raw.getBytes(StandardCharsets.UTF_8)).substring(0, 12);
    }
}
