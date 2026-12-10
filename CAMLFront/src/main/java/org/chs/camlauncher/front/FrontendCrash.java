package org.chs.camlauncher.front;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 前端未捕获异常的兜底：去重、限流、写日志，再交给 {@link Presenter} 呈现。
 *
 * <p>这条通道只覆盖"运行期"异常（JavaFX 回调、事件处理器、游离工作线程）。
 * 启动期失败走不到这里，原因有二：{@code Application.init()}/{@code start()} 抛出的异常
 * 由 {@code LauncherImpl} 直接打成一行 {@code Exception in Application init method}，
 * 不经过默认未捕获异常处理器；而且那条路径随后会 {@code tkExit()}，
 * 此时 {@code Platform.runLater} 变成静默丢弃。启动期失败因此必须由
 * {@code CAMLApplication} 自己捕获后再调用 {@link #reportStartupFailure(Throwable, boolean)}。</p>
 *
 * <p>处理器自身绝不能再抛异常，否则会无限递归；所有对外调用都包在 catch 里。</p>
 */
public final class FrontendCrash implements Thread.UncaughtExceptionHandler {
    /**
     * 一次会话最多弹出几个崩溃窗口。异常风暴（例如每次渲染都失败）时不能让用户被窗口淹没。
     */
    static final int MAX_WINDOWS = 3;

    private static final Logger LOGGER = LogManager.getLogger(FrontendCrash.class);

    private final Presenter presenter;
    private final Consumer<String> logSink;
    private final Set<String> reported = ConcurrentHashMap.newKeySet();
    private final AtomicInteger windows = new AtomicInteger();

    public FrontendCrash(Presenter presenter, Consumer<String> logSink) {
        this.presenter = Objects.requireNonNull(presenter, "presenter");
        this.logSink = logSink;
    }

    /** 把"异常类: 消息"压成一行摘要；没有消息时只给类名。 */
    public static String describe(Throwable error) {
        Throwable root = rootCause(error);
        String message = root.getMessage();
        String type = root.getClass().getName();
        return message == null || message.isBlank() ? type : type + ": " + message;
    }

    /** 完整堆栈文本，供窗口展示与复制。 */
    public static String details(Throwable error) {
        StringWriter buffer = new StringWriter();
        try (PrintWriter writer = new PrintWriter(buffer)) {
            rootCause(error).printStackTrace(writer);
        }
        return buffer.toString();
    }

    public static Throwable rootCause(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }

    /** 安装为 JVM 默认未捕获异常处理器。 */
    public void install() {
        Thread.setDefaultUncaughtExceptionHandler(this);
    }

    @Override
    public void uncaughtException(Thread thread, Throwable error) {
        try {
            reportRuntime(thread, error);
        } catch (Throwable ignored) {
            // 处理器自身抛异常会导致无限递归，这里必须彻底吞掉。
        }
    }

    /**
     * 处理一次运行期异常。
     *
     * @return 是否真的弹出了窗口（用于测试与诊断）
     */
    public boolean reportRuntime(Thread thread, Throwable error) {
        Throwable root = rootCause(error);
        if (isIgnorable(root)) {
            return false;
        }
        if (!reported.add(signature(root))) {
            return false;
        }
        if (windows.incrementAndGet() > MAX_WINDOWS) {
            LOGGER.warn("崩溃窗口已达上限（{} 个），后续异常只记录日志", MAX_WINDOWS);
            return false;
        }
        LOGGER.error("未捕获异常（线程 {}）", thread == null ? "unknown" : thread.getName(), root);
        appendLog(root);
        try {
            presenter.showUnhandled(root);
        } catch (RuntimeException | Error presentationFailure) {
            dumpPresentationFailure(presentationFailure);
        }
        return true;
    }

    /**
     * 处理一次启动期失败。
     *
     * @param waitForClose {@code init()} 阶段为 {@code true}：没有可用的 FX 事件循环依赖，
     *                     必须阻塞到窗口关闭；{@code start()} 阶段为 {@code false}，本就在 FX 线程上
     */
    public void reportStartupFailure(Throwable error, boolean waitForClose) {
        Throwable root = rootCause(error);
        LOGGER.error("启动器启动失败", root);
        appendLog(root);
        try {
            presenter.showStartupFailure(root, waitForClose);
        } catch (RuntimeException | Error presentationFailure) {
            dumpPresentationFailure(presentationFailure);
        }
    }

    private static void dumpPresentationFailure(Throwable failure) {
        // 屏幕上已经没有可用的界面了，只能退回 stderr；绝不能再次进入崩溃通道。
        System.err.println("[CAML] 崩溃窗口显示失败: " + failure);
        failure.printStackTrace(System.err);
    }

    private static boolean isIgnorable(Throwable error) {
        // 取消与线程中断是正常控制流，不是崩溃。
        return error instanceof CancellationException
                || error instanceof InterruptedException;
    }

    private static String signature(Throwable error) {
        String message = error.getMessage();
        return error.getClass().getName() + '|' + (message == null ? "" : message.strip());
    }

    private void appendLog(Throwable error) {
        Consumer<String> sink = logSink;
        if (sink == null) {
            return;
        }
        try {
            // 以 [FATAL] 开头：LatestLogService 会因此把本次日志归档为 .log.gz。
            sink.accept(String.format(Locale.ROOT, "[FATAL] %s", describe(error)));
        } catch (RuntimeException ignored) {
            // 后端日志服务可能尚未启动或已关闭，写日志失败不能反过来影响崩溃处理。
        }
    }

    /** 崩溃窗口的呈现方式；由 {@code CAMLApplication} 实现。 */
    public interface Presenter {
        /**
         * 运行期未捕获异常：不阻塞，返回后主界面应继续可用。
         *
         * @param error 根因异常
         */
        void showUnhandled(Throwable error);

        /**
         * 启动期失败。
         *
         * @param error        根因异常
         * @param waitForClose 为 {@code true} 时方法返回前窗口必须已经关闭
         */
        void showStartupFailure(Throwable error, boolean waitForClose);
    }
}
