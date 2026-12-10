package org.chs.camlauncher.front.view.common;

import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 启动器崩溃/启动失败窗口。
 *
 * <p>这个窗口必须在"什么都可能已经坏了"的前提下可用，因此刻意做到三条：</p>
 * <ul>
 *   <li>不依赖 {@code CamlTheme}、{@code app.css} 或 {@code CAMLUI} 的控件，
 *       全部使用内联样式与原生 JavaFX 节点；</li>
 *   <li>不依赖 {@code MainView} 或任何页面状态，独立 {@link Stage}，
 *       因此可以覆盖 {@code Application.init()} 阶段——那时还没有任何 {@code Stage}，
 *       主舞台替换方案在该阶段根本无法实现；</li>
 *   <li>文案全部由调用方注入，允许缺省（{@code null} 表示不显示该按钮），
 *       便于在语言服务未就绪时兜底，也便于测试。</li>
 * </ul>
 *
 * <p>窗口只用 {@code show()} 而不是 {@code showAndWait()}：崩溃常常发生在事件分发中途，
 * 嵌套事件循环会推迟调用方的清理逻辑。</p>
 */
public final class CrashWindow {
    private static final double WIDTH = 620;
    private static final double DETAILS_HEIGHT = 210;

    private static final String MONOSPACE = "-fx-font-family: 'Consolas', 'Menlo', monospace; ";

    private final Stage stage;
    private final Button copyButton;
    private final Button closeButton;
    private final Button quitButton;
    private final Runnable fireClosed;

    private CrashWindow(Stage stage, Button copyButton, Button closeButton, Button quitButton,
                        Runnable fireClosed) {
        this.stage = stage;
        this.copyButton = copyButton;
        this.closeButton = closeButton;
        this.quitButton = quitButton;
        this.fireClosed = fireClosed;
    }

    /**
     * 构建窗口但不显示；显示由调用方通过 {@link #show()} 决定。
     *
     * @param content    全部文案；{@code closeLabel}/{@code copyLabel} 为 {@code null} 时隐藏对应按钮
     * @param owner      属主窗口，可为 {@code null}（{@code init()} 阶段没有窗口）
     * @param modal      是否窗口级模态；{@code owner} 为空时自动退化为非模态
     * @param onClose    关闭窗口后执行（含点右上角关闭按钮）
     * @param onQuit     点"退出启动器"后执行
     * @param copySink   复制详情的落地方式；生产用剪贴板，测试可注入收集器
     */
    public static CrashWindow create(Content content, Window owner, boolean modal,
                                     Runnable onClose, Runnable onQuit, Consumer<String> copySink) {
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(onClose, "onClose");
        Objects.requireNonNull(onQuit, "onQuit");
        Objects.requireNonNull(copySink, "copySink");

        Label title = new Label(content.title());
        title.setWrapText(true);
        title.setStyle("-fx-font-size: 17px; -fx-font-weight: bold;");

        Label intro = new Label(content.intro());
        intro.setWrapText(true);
        intro.setMaxWidth(WIDTH);
        intro.setStyle("-fx-font-size: 13px;");

        Label summary = new Label(content.summary());
        summary.setWrapText(true);
        summary.setMaxWidth(WIDTH);
        summary.setStyle(MONOSPACE + "-fx-font-size: 12px;");

        Label detailsTitle = new Label(content.detailsTitle());
        detailsTitle.setStyle("-fx-font-size: 13px; -fx-font-weight: bold;");

        TextArea details = new TextArea(content.details());
        details.setEditable(false);
        details.setWrapText(false);
        details.setPrefHeight(DETAILS_HEIGHT);
        details.setStyle(MONOSPACE + "-fx-font-size: 11px;");

        VBox body = new VBox(10, title, intro, summary, detailsTitle, details);
        if (content.logHint() != null && !content.logHint().isBlank()) {
            Label logHint = new Label(content.logHint());
            logHint.setWrapText(true);
            logHint.setMaxWidth(WIDTH);
            logHint.setStyle(MONOSPACE + "-fx-font-size: 11px; -fx-opacity: 0.8;");
            body.getChildren().add(logHint);
        }

        Button copy = content.copyLabel() == null ? null : button(content.copyLabel());
        Button close = content.closeLabel() == null ? null : button(content.closeLabel());
        Button quit = content.quitLabel() == null ? null : button(content.quitLabel());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox actions = new HBox(10);
        if (copy != null) {
            actions.getChildren().add(copy);
        }
        actions.getChildren().add(spacer);
        if (quit != null) {
            actions.getChildren().add(quit);
        }
        if (close != null) {
            actions.getChildren().add(close);
        }

        VBox root = new VBox(16, body, actions);
        root.setStyle("-fx-padding: 20px; -fx-background-color: white;");
        root.setPrefWidth(WIDTH + 40);

        Stage stage = new Stage();
        if (owner != null) {
            stage.initOwner(owner);
            if (modal && owner.isShowing()) {
                stage.initModality(Modality.WINDOW_MODAL);
            }
            // 复用主窗口图标，避免任务栏出现一个无图标窗口（Window 没有 getIcons）。
            if (owner instanceof Stage ownerStage) {
                stage.getIcons().setAll(ownerStage.getIcons());
            }
        }
        stage.setTitle(content.title());
        stage.setScene(new Scene(root));
        stage.setMinWidth(WIDTH);
        stage.setResizable(true);
        // onClose 必须恰好执行一次：点按钮、点右上角关闭、程序调用 close() 都会走到这里。
        AtomicBoolean closed = new AtomicBoolean();
        Runnable fireClosed = () -> {
            if (closed.compareAndSet(false, true)) {
                onClose.run();
            }
        };
        stage.setOnHidden(event -> fireClosed.run());

        if (copy != null) {
            copy.setOnAction(event -> copySink.accept(
                    content.summary() + System.lineSeparator() + System.lineSeparator()
                            + content.details()
                            + (content.logHint() == null || content.logHint().isBlank()
                            ? "" : System.lineSeparator() + content.logHint())));
        }
        if (close != null) {
            // 窗口尚未显示时 close() 不会触发 WINDOW_HIDDEN，因此这里显式补一次；
            // fireClosed 幂等，已显示时不会重复回调。
            close.setOnAction(event -> {
                stage.close();
                fireClosed.run();
            });
        }
        if (quit != null) {
            quit.setOnAction(event -> onQuit.run());
        }

        stage.sizeToScene();
        return new CrashWindow(stage, copy, close, quit, fireClosed);
    }

    private static Button button(String label) {
        Button button = new Button(label);
        button.setMinWidth(96);
        return button;
    }

    public void show() {
        stage.show();
        stage.toFront();
    }

    public void close() {
        stage.close();
        // 与关闭按钮一致：未显示过的窗口不会发出 WINDOW_HIDDEN。
        fireClosed.run();
    }

    public Stage stage() {
        return stage;
    }

    /** 复制按钮；{@code copyLabel} 为 {@code null} 时为 {@code null}。 */
    public Button copyButton() {
        return copyButton;
    }

    /** 关闭（继续使用）按钮；启动期失败时为 {@code null}。 */
    public Button closeButton() {
        return closeButton;
    }

    public Button quitButton() {
        return quitButton;
    }

    /**
     * 一个崩溃窗口要显示的全部文案。
     *
     * @param title        窗口标题，同时用作标题栏文字
     * @param intro        说明段落
     * @param summary      一行摘要，通常是"异常类: 消息"
     * @param detailsTitle "错误详情"之类的分组标题
     * @param details      完整堆栈
     * @param copyLabel    复制按钮文案；{@code null} 表示不提供
     * @param closeLabel   关闭按钮文案；{@code null} 表示不提供（启动期失败）
     * @param quitLabel    退出按钮文案；{@code null} 表示不提供
     * @param logHint      日志文件位置提示；{@code null} 表示不显示
     */
    public record Content(String title, String intro, String summary, String detailsTitle,
                          String details, String copyLabel, String closeLabel, String quitLabel,
                          String logHint) {
        public Content {
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(intro, "intro");
            Objects.requireNonNull(summary, "summary");
            Objects.requireNonNull(detailsTitle, "detailsTitle");
            Objects.requireNonNull(details, "details");
        }
    }
}
