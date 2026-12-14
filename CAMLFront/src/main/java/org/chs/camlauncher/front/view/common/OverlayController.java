package org.chs.camlauncher.front.view.common;

import javafx.scene.Node;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 遮罩栈的唯一状态源；宿主通过监听器渲染栈顶。
 */
public final class OverlayController implements OverlayService {
    private final OverlayStack stack = new OverlayStack();
    private Consumer<OverlayEntry> listener = entry -> {
    };

    @Override
    public void show(OverlayOwner owner, Node content, boolean blocking) {
        stack.show(new OverlayEntry(owner, content, blocking));
        publish();
    }

    @Override
    public void dismiss(OverlayOwner owner) {
        stack.dismiss(owner);
        publish();
    }

    @Override
    public void dismissTop() {
        stack.dismissTop();
        publish();
    }

    public void clear() {
        stack.clear();
        publish();
    }

    public OverlayEntry top() {
        return stack.top();
    }

    public boolean contains(OverlayOwner owner) {
        return stack.contains(owner);
    }

    public void setListener(Consumer<OverlayEntry> listener) {
        this.listener = listener == null ? entry -> {
        } : listener;
        publish();
    }

    private void publish() {
        listener.accept(stack.top());
    }
}
