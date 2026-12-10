package org.chs.camlauncher.front.view.common;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashWindowTest {
    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
        // 崩溃窗口常常是唯一窗口：关掉它会触发隐式退出并拆掉工具包，
        // 后续测试的 runLater 就永远不会执行。这里关掉隐式退出。
        Platform.setImplicitExit(false);
    }

    private static CrashWindow.Content runtimeContent() {
        return new CrashWindow.Content(
                "CAML 遇到问题",
                "启动器遇到未处理的错误。",
                "java.lang.IllegalStateException: boom",
                "错误详情",
                "java.lang.IllegalStateException: boom\n\tat Example.run(Example.java:1)",
                "复制详情",
                "关闭",
                "退出启动器",
                "日志文件：/tmp/latest.log");
    }

    private static CrashWindow.Content startupContent() {
        return new CrashWindow.Content(
                "CAML 遇到问题",
                "启动器启动失败，无法继续运行。",
                "java.lang.IllegalStateException: boom",
                "错误详情",
                "stack",
                "复制详情",
                null,
                "退出启动器",
                "日志文件：/tmp/latest.log");
    }

    @Test
    void runtimeWindowOffersCopyCloseAndQuit() throws Exception {
        CrashWindow window = onFxThread(() -> CrashWindow.create(
                runtimeContent(), null, false, () -> {
                }, () -> {
                }, text -> {
                }));

        assertNotNull(window.copyButton());
        assertNotNull(window.closeButton());
        assertNotNull(window.quitButton());
        assertEquals("CAML 遇到问题", window.stage().getTitle());
    }

    @Test
    void startupWindowHasNoContinueButton() throws Exception {
        CrashWindow window = onFxThread(() -> CrashWindow.create(
                startupContent(), null, false, () -> {
                }, () -> {
                }, text -> {
                }));

        // 启动阶段没有"继续使用"这个选项：窗口里只有退出。
        assertNull(window.closeButton());
        assertNotNull(window.quitButton());
    }

    @Test
    void windowShowsSummaryDetailsAndLogHint() throws Exception {
        CrashWindow window = onFxThread(() -> CrashWindow.create(
                runtimeContent(), null, false, () -> {
                }, () -> {
                }, text -> {
                }));

        List<String> labels = onFxThread(() -> texts(window.stage().getScene().getRoot()));
        assertTrue(labels.contains("java.lang.IllegalStateException: boom"),
                "窗口必须显示异常摘要");
        assertTrue(labels.contains("日志文件：/tmp/latest.log"),
                "窗口必须给出日志位置");
        TextArea details = onFxThread(
                () -> first(window.stage().getScene().getRoot(), TextArea.class));
        assertNotNull(details);
        assertTrue(details.getText().contains("Example.run"), "窗口必须显示完整堆栈");
        assertFalse(details.isEditable(), "堆栈必须只读");
    }

    @Test
    void copyButtonFeedsInjectedSinkInsteadOfTheClipboard() throws Exception {
        AtomicReference<String> copied = new AtomicReference<>();
        CrashWindow window = onFxThread(() -> CrashWindow.create(
                runtimeContent(), null, false, () -> {
                }, () -> {
                }, copied::set));

        onFxThread(() -> {
            window.copyButton().fire();
            return null;
        });

        String text = copied.get();
        assertNotNull(text, "复制按钮必须把内容交给注入的接收方");
        assertTrue(text.contains("java.lang.IllegalStateException: boom"));
        assertTrue(text.contains("Example.run"));
        assertTrue(text.contains("/tmp/latest.log"));
    }

    @Test
    void closeAndQuitRunTheirOwnCallbacks() throws Exception {
        AtomicBoolean closeCalled = new AtomicBoolean();
        AtomicBoolean quitCalled = new AtomicBoolean();
        CrashWindow window = onFxThread(() -> CrashWindow.create(
                runtimeContent(), null, false, () -> closeCalled.set(true),
                () -> quitCalled.set(true), text -> {
                }));

        onFxThread(() -> {
            window.closeButton().fire();
            return null;
        });
        assertTrue(closeCalled.get(), "关闭按钮应触发 onClose");
        assertFalse(quitCalled.get(), "关闭按钮不应触发 onQuit");
    }

    @Test
    void quitButtonIsIndependentFromClose() throws Exception {
        AtomicBoolean closeCalled = new AtomicBoolean();
        AtomicBoolean quitCalled = new AtomicBoolean();
        CrashWindow window = onFxThread(() -> CrashWindow.create(
                runtimeContent(), null, false, () -> closeCalled.set(true),
                () -> quitCalled.set(true), text -> {
                }));

        onFxThread(() -> {
            window.quitButton().fire();
            return null;
        });
        assertTrue(quitCalled.get(), "退出按钮应触发 onQuit");
    }

    @Test
    void hiddenWindowRunsCloseCallback() throws Exception {
        AtomicBoolean closeCalled = new AtomicBoolean();
        CrashWindow window = onFxThread(() -> CrashWindow.create(
                runtimeContent(), null, false, () -> closeCalled.set(true), () -> {
                }, text -> {
                }));

        onFxThread(() -> {
            window.stage().show();
            window.close();
            return null;
        });

        assertTrue(closeCalled.get(), "关闭窗口（含右上角关闭）必须触发 onClose");
    }

    @Test
    void contentRejectsMissingCoreText() {
        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
                () -> new CrashWindow.Content(
                        "t", "i", "s", "d", null, null, null, null, null));
    }

    private static List<String> texts(Parent root) {
        List<String> result = new ArrayList<>();
        for (Label label : all(root, Label.class)) {
            result.add(label.getText());
        }
        return result;
    }

    private static <T> List<T> all(Parent root, Class<T> type) {
        List<T> result = new ArrayList<>();
        collect(root, type, result);
        return result;
    }

    private static <T> void collect(Node node, Class<T> type, List<T> result) {
        if (type.isInstance(node)) {
            result.add(type.cast(node));
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                collect(child, type, result);
            }
        }
    }

    private static <T> T first(Parent root, Class<T> type) {
        List<T> found = all(root, type);
        return found.isEmpty() ? null : found.getFirst();
    }
}
