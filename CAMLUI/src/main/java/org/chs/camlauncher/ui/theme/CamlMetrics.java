package org.chs.camlauncher.ui.theme;

import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyDoubleWrapper;
import javafx.scene.Node;
import javafx.scene.Scene;

import java.util.Objects;

/**
 * CAML 组件在一个 Scene 内共用的 UI 缩放因子；1.0 对应设计基准字号 16px。
 *
 * <p>缩放保存在 Scene 属性中，不再有进程级静态可变状态。未加入 Scene 的节点按 1.0 处理，
 * 各 Scene 的缩放互不影响。</p>
 */
public final class CamlMetrics {
    private static final String PROPERTY_KEY = "org.chs.camlauncher.ui.metrics";
    private static final CamlMetrics UNBOUND = new CamlMetrics(true);

    private final ReadOnlyDoubleWrapper scale = new ReadOnlyDoubleWrapper(this, "scale", 1.0);
    private final boolean unbound;

    private CamlMetrics(boolean unbound) {
        this.unbound = unbound;
    }

    public static CamlMetrics of(Scene scene) {
        Objects.requireNonNull(scene, "scene");
        Object existing = scene.getProperties().get(PROPERTY_KEY);
        if (existing instanceof CamlMetrics metrics) {
            return metrics;
        }
        CamlMetrics created = new CamlMetrics(false);
        scene.getProperties().put(PROPERTY_KEY, created);
        return created;
    }

    /**
     * 返回节点所属 Scene 的缩放；未加入 Scene 时返回只读的 1.0。
     */
    public static CamlMetrics of(Node node) {
        Scene scene = node == null ? null : node.getScene();
        return scene == null ? UNBOUND : of(scene);
    }

    public double scale() {
        return scale.get();
    }

    public ReadOnlyDoubleProperty scaleProperty() {
        return scale.getReadOnlyProperty();
    }

    public void setScale(double scale) {
        if (unbound) {
            throw new IllegalStateException("不能修改未绑定到 Scene 的缩放");
        }
        if (scale <= 0 || !Double.isFinite(scale)) {
            throw new IllegalArgumentException("UI scale must be positive and finite");
        }
        this.scale.set(scale);
    }

    public double size(double designPx) {
        return designPx * scale();
    }
}
