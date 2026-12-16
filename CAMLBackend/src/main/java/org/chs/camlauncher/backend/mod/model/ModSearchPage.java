package org.chs.camlauncher.backend.mod.model;

import java.util.List;

/**
 * 一页 Mod 搜索结果。
 */
public record ModSearchPage(
        List<ModProjectSummary> items,
        int pageIndex,
        int pageSize,
        int totalCount,
        boolean hasNext,
        String nextCursor
) {
    public ModSearchPage {
        items = items == null ? List.of() : List.copyOf(items);
        nextCursor = nextCursor == null ? "" : nextCursor;
    }

    public ModSearchPage(List<ModProjectSummary> items, int pageIndex, int pageSize,
                         int totalCount, boolean hasNext) {
        this(items, pageIndex, pageSize, totalCount, hasNext, "");
    }
}
