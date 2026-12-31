package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.DownloadTask;

import java.io.IOException;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 受管下载任务的启动入口。
 *
 * <p>本题只负责构造受管任务并委托现有 {@link FrontendServices} 提交流程；
 * 执行、取消与终态交付继续由 {@link FrontendServices} 和受管下载包装承担。</p>
 */
final class DownloadTaskRunner {
    record Spec(String titleKey, Object[] titleArgs, String subject) {
        Spec {
            titleKey = Objects.requireNonNull(titleKey, "titleKey");
            titleArgs = titleArgs == null ? new Object[0] : titleArgs;
            subject = subject == null ? "" : subject;
        }
    }

    @FunctionalInterface
    interface Work<T> {
        T run(DownloadListener listener, DownloadCancellationToken token)
                throws IOException, InterruptedException;
    }

    private final DownloadTaskList tasks;

    DownloadTaskRunner(DownloadTaskList tasks) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
    }

    <T> DownloadTask startManaged(FrontendServices services, Spec spec, String operation,
                                  Work<T> work, Consumer<T> onSuccess, Consumer<String> onError,
                                  Consumer<DownloadTask> onStarted) {
        Objects.requireNonNull(services, "services");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(work, "work");
        DownloadTask.Managed managed = DownloadTask.createManaged(
                spec.titleKey(), spec.titleArgs(), spec.subject());
        FrontendServices.IoSupplier<T> supplier = () -> work.run(
                managed.task().telemetry(), managed.control().executionToken());
        return services.startManagedDownload(
                managed, operation, supplier, onSuccess, onError, onStarted, tasks::register);
    }
}
