package org.chs.camlauncher.front.view.common;

import javafx.scene.Node;

/**
 * 页面可用的遮罩服务。
 */
public interface OverlayService {
    void show(OverlayOwner owner, Node content, boolean blocking);

    void dismiss(OverlayOwner owner);

    void dismissTop();
}
