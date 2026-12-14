package org.chs.camlauncher.front.view.common;

import javafx.scene.Node;

import java.util.Objects;

/**
 * 一个遮罩条目。
 */
public record OverlayEntry(OverlayOwner owner, Node content, boolean blocking) {
    public OverlayEntry {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(content, "content");
    }
}
