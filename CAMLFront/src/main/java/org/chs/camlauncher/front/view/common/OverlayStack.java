package org.chs.camlauncher.front.view.common;

import java.util.ArrayList;
import java.util.List;

/**
 * 遮罩条目的纯状态栈；同一 owner 替换自身，不同 owner 叠加。
 */
final class OverlayStack {
    private final List<OverlayEntry> entries = new ArrayList<>();

    void show(OverlayEntry entry) {
        entries.removeIf(existing -> existing.owner() == entry.owner());
        entries.add(entry);
    }

    OverlayEntry dismiss(OverlayOwner owner) {
        for (int index = entries.size() - 1; index >= 0; index--) {
            OverlayEntry entry = entries.get(index);
            if (entry.owner() == owner) {
                entries.remove(index);
                return entry;
            }
        }
        return null;
    }

    OverlayEntry dismissTop() {
        return entries.isEmpty() ? null : entries.removeLast();
    }

    OverlayEntry top() {
        return entries.isEmpty() ? null : entries.getLast();
    }

    boolean contains(OverlayOwner owner) {
        return entries.stream().anyMatch(entry -> entry.owner() == owner);
    }

    void clear() {
        entries.clear();
    }
}
