package org.chs.camlauncher.front;

import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.layout.Region;
import javafx.scene.paint.Paint;
import javafx.stage.Screen;
import org.chs.camlauncher.backend.settings.WindowState;

import java.util.List;

/**
 * 窗口几何与场景背景的纯辅助逻辑。
 *
 * <p>从 {@link CAMLApplication} 抽出，便于把“恢复上次窗口状态”的计算与 JavaFX 应用生命周期分开。</p>
 */
final class WindowSupport {
    /**
     * 保存的窗口即使只与屏幕相交这么小的面积，也认为它仍落在该屏幕上。
     */
    private static final double MIN_VISIBLE_AREA = 64 * 64;

    private WindowSupport() {
    }

    static Paint backgroundFill(Region region) {
        if (region.getBackground() == null || region.getBackground().getFills().isEmpty()) {
            return null;
        }
        return region.getBackground().getFills().getFirst().getFill();
    }

    static void applySceneFill(Scene scene, Region region) {
        Paint fill = backgroundFill(region);
        if (fill != null) {
            scene.setFill(fill);
        }
    }

    /**
     * 根据保存的窗口状态计算启动窗口的位置、尺寸和还原后的屏幕。
     */
    static WindowPlacement resolvePlacement(WindowState saved) {
        Rectangle2D primary = Screen.getPrimary().getVisualBounds();
        List<Rectangle2D> screens = Screen.getScreens().stream()
                .map(Screen::getVisualBounds)
                .toList();
        return resolvePlacement(saved, primary, screens);
    }

    /**
     * 纯计算入口：给定主屏幕和全部屏幕可用区域，恢复或生成窗口放置信息。
     */
    static WindowPlacement resolvePlacement(
            WindowState saved, Rectangle2D primary, List<Rectangle2D> screens) {
        Rectangle2D screen = primary;
        WindowSizePlanner.WindowMetrics metrics = WindowSizePlanner.compute(
                screen.getMinX(), screen.getMinY(), screen.getWidth(), screen.getHeight());
        WindowSizePlanner.WindowGeometry geometry = metrics.window();
        boolean maximized = false;

        if (saved != null) {
            Rectangle2D restored = screenFor(saved, screens);
            if (restored != null) {
                screen = restored;
                metrics = WindowSizePlanner.compute(
                        screen.getMinX(), screen.getMinY(), screen.getWidth(), screen.getHeight());
                geometry = clampToScreen(saved, screen, metrics);
                maximized = saved.maximized();
            }
        }
        return new WindowPlacement(screen, metrics, geometry, maximized);
    }

    static Rectangle2D screenFor(WindowState state, List<Rectangle2D> screens) {
        Rectangle2D best = null;
        double bestArea = 0;
        for (Rectangle2D bounds : screens) {
            double width = Math.max(0, Math.min(state.x() + state.width(), bounds.getMaxX())
                    - Math.max(state.x(), bounds.getMinX()));
            double height = Math.max(0, Math.min(state.y() + state.height(), bounds.getMaxY())
                    - Math.max(state.y(), bounds.getMinY()));
            double area = width * height;
            if (area > bestArea) {
                bestArea = area;
                best = bounds;
            }
        }
        return bestArea >= MIN_VISIBLE_AREA ? best : null;
    }

    static WindowSizePlanner.WindowGeometry clampToScreen(
            WindowState state, Rectangle2D screen, WindowSizePlanner.WindowMetrics metrics) {
        double width = Math.clamp(state.width(), metrics.minWidth(), screen.getWidth());
        double height = Math.clamp(state.height(), metrics.minHeight(), screen.getHeight());
        double x = Math.clamp(state.x(), screen.getMinX(), screen.getMaxX() - width);
        double y = Math.clamp(state.y(), screen.getMinY(), screen.getMaxY() - height);
        return new WindowSizePlanner.WindowGeometry(x, y, width, height);
    }

    record WindowPlacement(
            Rectangle2D screen,
            WindowSizePlanner.WindowMetrics metrics,
            WindowSizePlanner.WindowGeometry geometry,
            boolean maximized
    ) {
    }
}
