package org.chs.camlauncher.front;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrontendCrashTest {
    private final RecordingPresenter presenter = new RecordingPresenter();
    private final List<String> logLines = Collections.synchronizedList(new ArrayList<>());

    @AfterEach
    void restoreHandler() {
        Thread.setDefaultUncaughtExceptionHandler(null);
    }

    private FrontendCrash crash() {
        return new FrontendCrash(presenter, logLines::add);
    }

    @Test
    void reportsOnceAndDeduplicatesTheSameFailure() {
        FrontendCrash crash = crash();

        assertTrue(crash.reportRuntime(Thread.currentThread(),
                new IllegalStateException("boom")));
        assertFalse(crash.reportRuntime(Thread.currentThread(),
                new IllegalStateException("boom")));

        assertEquals(1, presenter.unhandled.size(), "同一异常只能弹一次窗口");
    }

    @Test
    void sameMessageInDifferentTypesIsReportedSeparately() {
        FrontendCrash crash = crash();

        assertTrue(crash.reportRuntime(Thread.currentThread(), new IllegalStateException("boom")));
        assertTrue(crash.reportRuntime(Thread.currentThread(), new IllegalArgumentException("boom")));

        assertEquals(2, presenter.unhandled.size());
    }

    @Test
    void stopsCreatingWindowsAfterTheLimit() {
        FrontendCrash crash = crash();

        for (int index = 0; index < FrontendCrash.MAX_WINDOWS; index++) {
            assertTrue(crash.reportRuntime(Thread.currentThread(),
                    new IllegalStateException("boom-" + index)));
        }

        // 异常风暴时宁可只留日志，也不能让窗口无限堆积。
        assertFalse(crash.reportRuntime(Thread.currentThread(),
                new IllegalStateException("boom-overflow")));
        assertEquals(FrontendCrash.MAX_WINDOWS, presenter.unhandled.size());
    }

    @Test
    void ignoresCancellationAndInterruption() {
        FrontendCrash crash = crash();

        assertFalse(crash.reportRuntime(Thread.currentThread(), new CancellationException("x")));
        assertFalse(crash.reportRuntime(Thread.currentThread(),
                new InterruptedException("y")));

        assertTrue(presenter.unhandled.isEmpty());
        assertTrue(logLines.isEmpty());
    }

    @Test
    void writesAFatalMarkedLogLine() {
        FrontendCrash crash = crash();
        crash.reportRuntime(Thread.currentThread(), new IllegalStateException("boom"));

        assertEquals(1, logLines.size());
        assertTrue(logLines.getFirst().startsWith("[FATAL]"),
                "必须以 [FATAL] 开头，LatestLogService 才会归档日志");
        assertTrue(logLines.getFirst().contains("java.lang.IllegalStateException: boom"));
    }

    @Test
    void presentingFailureDoesNotEscapeOrRecurse() {
        FrontendCrash crash = new FrontendCrash(new FrontendCrash.Presenter() {
            @Override
            public void showUnhandled(Throwable error) {
                throw new IllegalStateException("presenter exploded");
            }

            @Override
            public void showStartupFailure(Throwable error, boolean waitForClose) {
                throw new IllegalStateException("presenter exploded");
            }
        }, logLines::add);

        assertTrue(crash.reportRuntime(Thread.currentThread(), new IllegalStateException("boom")),
                "呈现失败不应改变已报告的事实");
        // reportStartupFailure 也不能抛：启动路径上抛出去就是又一次静默退出。
        crash.reportStartupFailure(new IllegalStateException("startup"), true);
    }

    @Test
    void uncaughtExceptionNeverThrows() {
        FrontendCrash crash = new FrontendCrash(new FrontendCrash.Presenter() {
            @Override
            public void showUnhandled(Throwable error) {
                throw new StackOverflowError("boom");
            }

            @Override
            public void showStartupFailure(Throwable error, boolean waitForClose) {
                throw new StackOverflowError("boom");
            }
        }, line -> {
            throw new IllegalStateException("log sink exploded");
        });

        crash.uncaughtException(Thread.currentThread(), new IllegalStateException("boom"));
        assertTrue(presenter.unhandled.isEmpty());
    }

    @Test
    void startupFailureForwardsTheBlockingFlag() {
        FrontendCrash crash = crash();

        crash.reportStartupFailure(new IllegalStateException("boom"), true);
        assertEquals(Boolean.TRUE, presenter.startupWaitFlag);

        crash.reportStartupFailure(new IllegalStateException("boom-2"), false);
        assertEquals(Boolean.FALSE, presenter.startupWaitFlag);
    }

    @Test
    void describeAndDetailsUseTheRootCause() {
        IllegalStateException root = new IllegalStateException("boom");
        RuntimeException wrapper = new RuntimeException("wrapper", root);

        assertEquals("java.lang.IllegalStateException: boom", FrontendCrash.describe(wrapper));
        assertTrue(FrontendCrash.details(wrapper).contains("IllegalStateException: boom"));
        assertSame(root, FrontendCrash.rootCause(wrapper));
    }

    @Test
    void describeWithoutMessageFallsBackToTheType() {
        assertEquals("java.lang.IllegalStateException",
                FrontendCrash.describe(new IllegalStateException()));
    }

    @Test
    void installRegistersItselfAsTheDefaultHandler() {
        FrontendCrash crash = crash();
        crash.install();

        assertSame(crash, Thread.getDefaultUncaughtExceptionHandler());
    }

    @Test
    void nullLogSinkIsTolerated() {
        FrontendCrash crash = new FrontendCrash(presenter, null);

        assertTrue(crash.reportRuntime(Thread.currentThread(), new IllegalStateException("boom")));
        assertNull(Thread.getDefaultUncaughtExceptionHandler());
    }

    private static final class RecordingPresenter implements FrontendCrash.Presenter {
        private final List<Throwable> unhandled = new ArrayList<>();
        private Boolean startupWaitFlag;

        @Override
        public void showUnhandled(Throwable error) {
            unhandled.add(error);
        }

        @Override
        public void showStartupFailure(Throwable error, boolean waitForClose) {
            startupWaitFlag = waitForClose;
        }
    }
}

