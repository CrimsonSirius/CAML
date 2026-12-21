package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadLifecycleAcceptanceTest {
    @TempDir
    Path tempDirectory;

    private CAMLBackend backend;
    private UiTextTestScope uiText;
    private FrontendServices services;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @BeforeEach
    void setUp() throws Exception {
        uiText = UiTextTestScope.initialize(tempDirectory.resolve("ui"));
        backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("backend-data"), tempDirectory.resolve("backend-game")));
        services = new FrontendServices(backend);
    }

    @AfterEach
    void tearDown() {
        if (services != null) {
            services.shutdown();
        }
        if (backend != null) {
            backend.close();
        }
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void managedAndLegacyWorkBodiesShareOneQueueAndStartInOrder() throws Exception {
        DownloadTask.Managed a = managed("acceptance-A");
        DownloadTask.Managed b = managed("acceptance-B");
        DownloadTask.Managed c = managed("acceptance-C");
        CountDownLatch allManagedTerminal = new CountDownLatch(3);
        a.task().addListener(allManagedTerminal::countDown);
        b.task().addListener(allManagedTerminal::countDown);
        c.task().addListener(allManagedTerminal::countDown);
        CountDownLatch aEntered = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        CountDownLatch legacyDone = new CountDownLatch(1);
        List<String> order = new CopyOnWriteArrayList<>();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();

        services.submitDownloadTask("acceptance-A", a.control(),
                trackedWork("A", aEntered, releaseA, order, workCalls, active, maxActive),
                value -> { }, message -> { });
        assertTrue(aEntered.await(5, TimeUnit.SECONDS));

        services.submitDownloadTask("acceptance-B", b.control(),
                trackedWork("B", null, null, order, workCalls, active, maxActive),
                value -> { }, message -> { });
        services.submitDownloadTask("acceptance-C", c.control(),
                trackedWork("C", null, null, order, workCalls, active, maxActive),
                value -> { }, message -> { });
        services.runDownload("acceptance-D",
                trackedWork("D", null, null, order, workCalls, active, maxActive),
                value -> legacyDone.countDown(), message -> legacyDone.countDown());

        assertEquals(DownloadTaskState.RUNNING, a.task().state());
        assertEquals(DownloadTaskState.QUEUED, b.task().state());
        assertEquals(DownloadTaskState.QUEUED, c.task().state());
        assertTrue(b.task().isActive());
        assertTrue(c.task().isActive());
        assertFalse(b.task().isRunning());
        assertFalse(c.task().isRunning());
        assertEquals(1, workCalls.get(), "阻塞期间只允许 A 的工作体进入");
        assertEquals(1, active.get());
        assertEquals(1, maxActive.get());
        assertEquals(1, legacyDone.getCount(), "旧 runDownload 不得绕过受管队列");
        assertTrue(order.isEmpty(), order.toString());

        releaseA.countDown();
        assertTrue(allManagedTerminal.await(10, TimeUnit.SECONDS));
        assertTrue(legacyDone.await(10, TimeUnit.SECONDS));
        onFxThread(() -> null);

        assertEquals(List.of("A", "B", "C", "D"), order);
        assertEquals(4, workCalls.get());
        assertEquals(1, maxActive.get());
        assertEquals(0, active.get());
        assertEquals(DownloadTaskState.SUCCEEDED, a.task().state());
        assertEquals(DownloadTaskState.SUCCEEDED, b.task().state());
        assertEquals(DownloadTaskState.SUCCEEDED, c.task().state());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void cancellationDoesNotOverwriteIndependentBackendFailureContext() throws Exception {
        DownloadTask.Managed managed = managed("cancel-independent-failure");
        DownloadTask task = managed.task();
        BackendError backendError = BackendError.of(
                "metadata.versionJsonHashMismatch", "version.json");
        BackendException backendFailure = new BackendException(backendError);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch error = new CountDownLatch(1);
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicReference<String> errorMessage = new AtomicReference<>();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        task.addListener(terminal::countDown);

        services.submitDownloadTask("cancel-independent-failure", managed.control(), () -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                return "unexpected";
            } catch (InterruptedException interrupted) {
                throw backendFailure;
            }
        }, value -> successCalls.incrementAndGet(), message -> {
            errorMessage.set(message);
            errorCalls.incrementAndGet();
            error.countDown();
        });

        assertTrue(entered.await(5, TimeUnit.SECONDS));
        assertTrue(task.cancel());
        assertTrue(error.await(5, TimeUnit.SECONDS));
        assertTrue(terminal.await(5, TimeUnit.SECONDS));
        onFxThread(() -> null);

        String expected = ErrorText.translate(backendError);
        assertEquals(DownloadTaskState.FAILED, task.state());
        assertTrue(task.isCancellationRequested());
        assertEquals(expected, task.snapshot().failureMessage());
        assertEquals(expected, errorMessage.get());
        assertEquals(UiText.tr("metadata.versionJsonHashMismatch", "version.json"), expected);
        assertTrue(expected.contains("version.json"));
        assertFalse(expected.equals(UiText.tr("download.progress.cancelledHint")));
        assertEquals(0, successCalls.get());
        assertEquals(1, errorCalls.get());
        assertEquals(1, notifications.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    private static DownloadTask.Managed managed(String subject) {
        return DownloadTask.createManaged(
                "download.progress.title", new Object[]{subject}, subject);
    }

    private static FrontendServices.IoSupplier<String> trackedWork(
            String label,
            CountDownLatch entered,
            CountDownLatch release,
            List<String> order,
            AtomicInteger workCalls,
            AtomicInteger active,
            AtomicInteger maxActive) {
        return () -> {
            workCalls.incrementAndGet();
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            try {
                if (entered != null) {
                    entered.countDown();
                }
                if (release != null && !release.await(15, TimeUnit.SECONDS)) {
                    throw new IOException("timed out waiting to release " + label);
                }
                order.add(label);
                return label;
            } finally {
                active.decrementAndGet();
            }
        };
    }
}
