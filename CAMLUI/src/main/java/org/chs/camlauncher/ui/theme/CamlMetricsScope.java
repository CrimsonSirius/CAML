package org.chs.camlauncher.ui.theme;

import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyDoubleWrapper;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.scene.Node;
import javafx.scene.Scene;

import java.util.Objects;

/**
 * 把一个节点绑定到所属 Scene 的 {@link CamlMetrics}，场景切换或缩放变化时通知组件重新布局。
 */
public final class CamlMetricsScope {
    private final Runnable onChange;
    private final ReadOnlyDoubleWrapper scale = new ReadOnlyDoubleWrapper(this, "scale", 1.0);
    private final ChangeListener<Number> scaleListener;
    private final WeakChangeListener<Number> weakScaleListener;
    private final ChangeListener<Scene> sceneListener;
    private CamlMetrics metrics;

    public CamlMetricsScope(Node node, Runnable onChange) {
        Objects.requireNonNull(node, "node");
        this.onChange = Objects.requireNonNull(onChange, "onChange");
        this.scaleListener = (observable, oldValue, newValue) -> updateScale(true);
        this.weakScaleListener = new WeakChangeListener<>(scaleListener);
        this.sceneListener = (observable, oldScene, newScene) -> bind(newScene, true);
        node.sceneProperty().addListener(sceneListener);
        bind(node.getScene(), false);
    }

    private void bind(Scene scene, boolean notify) {
        if (metrics != null) {
            metrics.scaleProperty().removeListener(weakScaleListener);
        }
        metrics = scene == null ? null : CamlMetrics.of(scene);
        if (metrics != null) {
            metrics.scaleProperty().addListener(weakScaleListener);
        }
        updateScale(notify);
    }

    private void updateScale(boolean notify) {
        double value = metrics == null ? 1.0 : metrics.scale();
        if (Double.compare(scale.get(), value) == 0) {
            return;
        }
        scale.set(value);
        if (notify) {
            onChange.run();
        }
    }

    public double scale() {
        return scale.get();
    }

    public double size(double designPx) {
        return designPx * scale();
    }

    public ReadOnlyDoubleProperty scaleProperty() {
        return scale.getReadOnlyProperty();
    }
}
