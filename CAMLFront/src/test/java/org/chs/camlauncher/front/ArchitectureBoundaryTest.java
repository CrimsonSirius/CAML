package org.chs.camlauncher.front;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.EvaluationResult;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadPolicyStore;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 把 README「架构约束」变成可执行的断言。
 *
 * <p>这些边界此前只靠代码评审维持：一次误加的 {@code Files.write} 或 {@code javafx}
 * import 不会被任何测试发现。这里放在 CAMLFront 的测试里，因为它能同时看到后端、UI
 * 与前端模块的字节码。</p>
 */
class ArchitectureBoundaryTest {
    private static final String DOWNLOAD_TASK =
            "org.chs.camlauncher.front.task.DownloadTask";
    private static final String DOWNLOAD_TASK_CONTROL =
            "org.chs.camlauncher.front.task.DownloadTask$Control";
    private static final String DOWNLOAD_TELEMETRY =
            "org.chs.camlauncher.front.task.DownloadTelemetry";

    private static JavaClasses classes;

    @BeforeAll
    static void importClasses() {
        classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.chs.camlauncher");
    }

    @Test
    void backendDoesNotDependOnJavaFx() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.backend..")
                .should().dependOnClassesThat().resideInAnyPackage("javafx..")
                .because("CAMLBackend 必须是纯 Java，不依赖 JavaFX");

        rule.check(classes);
    }

    @Test
    void backendDoesNotDependOnFrontOrUi() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.backend..")
                .should().dependOnClassesThat()
                .resideInAnyPackage("org.chs.camlauncher.front..", "org.chs.camlauncher.ui..")
                .because("依赖方向是 CAMLFront → CAMLBackend，后端不能反向依赖界面");

        rule.check(classes);
    }

    @Test
    void uiDoesNotDependOnBackendFrontOrLanguage() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.ui..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.chs.camlauncher.backend..",
                        "org.chs.camlauncher.front..",
                        "org.chs.camlauncher.language..")
                .because("CAMLUI 只依赖 JavaFX 和自身 CSS");

        rule.check(classes);
    }

    @Test
    void frontDoesNotUseProcessesOrHttpDirectly() {
        noClasses().that().resideInAPackage("org.chs.camlauncher.front..")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.lang.ProcessBuilder")
                .because("进程启动必须留在后端").check(classes);
        noClasses().that().resideInAPackage("org.chs.camlauncher.front..")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.lang.Runtime")
                .because("进程启动必须留在后端").check(classes);
        noClasses().that().resideInAPackage("org.chs.camlauncher.front..")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.nio.file.Files")
                .because("文件读写必须留在后端").check(classes);
        noClasses().that().resideInAPackage("org.chs.camlauncher.front..")
                .should().dependOnClassesThat().resideInAnyPackage("java.net.http..")
                .because("HTTP 必须留在后端").check(classes);
    }

    @Test
    void viewsDoNotDependOnControllersOrModelServices() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.front.view..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.chs.camlauncher.front.controller..",
                        "org.chs.camlauncher.front.model..")
                .because("View 只能通过 ViewModel 发起命令和读取状态");

        rule.check(classes);
    }

    @Test
    void viewModelsDoNotDependOnViewsOrJavaFxSceneTypes() {
        ArchRule noViews = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.front.viewmodel..")
                .should().dependOnClassesThat().resideInAPackage(
                        "org.chs.camlauncher.front.view..")
                .because("ViewModel 不能反向依赖 View");
        ArchRule noScene = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.front.viewmodel..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "javafx.scene..", "javafx.stage..")
                .because("ViewModel 只持有可观察状态和命令，不操作 Scene/Stage/Node");

        noViews.check(classes);
        noScene.check(classes);
    }

    @Test
    void downloadExecutionComponentsDoNotDependOnPolicyStoreOrSettingsService() {
        String[] executionPackages = {
                "org.chs.camlauncher.backend.download..",
                "org.chs.camlauncher.backend.instance.install..",
                "org.chs.camlauncher.backend.io..",
                "org.chs.camlauncher.backend.launch..",
                "org.chs.camlauncher.backend.loader..",
                "org.chs.camlauncher.backend.metadata..",
                "org.chs.camlauncher.backend.mod..",
                "org.chs.camlauncher.backend.modpack.."
        };
        ArchRule noStore = noClasses()
                .that().resideInAnyPackage(executionPackages)
                .should().dependOnClassesThat().haveFullyQualifiedName(
                        "org.chs.camlauncher.backend.download.DownloadPolicyStore")
                .because("DownloadTaskSnapshot 必须在入口捕获后显式传递，执行组件不得在任务中途读取 Store");

        ArchRule noSettings = noClasses()
                .that().resideInAnyPackage(executionPackages)
                .should().dependOnClassesThat().haveFullyQualifiedName(
                        "org.chs.camlauncher.backend.settings.SettingsService")
                .because("设置只允许 Facade 读写，下载执行组件必须使用调用方传入的快照");

        noStore.check(classes);
        noSettings.check(classes);
    }

    @Test
    void downloadStateRulesStayIndependentOfUiServicesAndPersistence() {
        String state = "org.chs.camlauncher.front.task.DownloadTaskState";
        String transitions = "org.chs.camlauncher.front.task.DownloadTaskTransitions";
        String lifecycle = "org.chs.camlauncher.front.task.DownloadTaskLifecycle";
        assertTrue(classes.contain(state), "ArchUnit 未导入 DownloadTaskState");
        assertTrue(classes.contain(transitions), "ArchUnit 未导入 DownloadTaskTransitions");
        assertTrue(classes.contain(lifecycle), "ArchUnit 未导入 DownloadTaskLifecycle");

        DescribedPredicate<JavaClass> stateRules = DescribedPredicate.describe(
                "下载状态枚举、转换表与纯生命周期",
                type -> Set.of(state, transitions, lifecycle).contains(type.getName()));
        ArchRule rule = noClasses()
                .that(stateRules)
                .should().dependOnClassesThat().resideInAnyPackage(
                        "javafx..",
                        "org.chs.camlauncher.front.view..",
                        "org.chs.camlauncher.front.viewmodel..",
                        "org.chs.camlauncher.front.model..",
                        "org.chs.camlauncher.front.text..",
                        "java.net..",
                        "java.nio.file..",
                        "org.chs.camlauncher.backend.settings..")
                .because("纯状态规则不得依赖 View、ViewModel、FrontendServices、JavaFX、网络、文件系统、"
                        + "文本服务或后端设置服务");

        rule.check(classes);
        policyStoreRule(stateRules).check(classes);
    }

    @Test
    void viewsOnlyReadTaskStateAndRequestCancellation() {
        assertTrue(classes.contain(DOWNLOAD_TASK), "ArchUnit 未导入 DownloadTask");
        assertTrue(classes.contain(DOWNLOAD_TASK_CONTROL), "ArchUnit 未导入 DownloadTask.Control");
        assertTrue(classes.contain(DOWNLOAD_TELEMETRY), "ArchUnit 未导入 DownloadTelemetry");

        ArchRule rule = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.front.view..")
                .should().accessTargetWhere(taskStateWrites())
                .because("View 只能读取快照并发起取消请求，状态写操作必须由生命周期或受管执行器完成");

        rule.check(classes);
    }

    @Test
    void policyStoreRuleCatchesDependencyOutsidePackageMatching() {
        JavaClasses fixtures = new ClassFileImporter().importClasses(
                PolicyStoreDependentFixture.class, DownloadPolicyStore.class);
        EvaluationResult result = policyStoreRule(DescribedPredicate.describe(
                "策略 Store 违规夹具",
                type -> type.getName().equals(PolicyStoreDependentFixture.class.getName())))
                .evaluate(fixtures);

        assertTrue(result.hasViolation(),
                "精确类名规则必须拦截 DownloadPolicyStore 依赖: " + result.getFailureReport());
        assertTrue(result.getFailureReport().toString().contains("DownloadPolicyStore"),
                result.getFailureReport().toString());
    }

    @Test
    void viewAccessRuleCatchesCallsMethodReferencesAndTelemetryWrites() {
        JavaClasses fixtures = new ClassFileImporter().importClasses(
                ViewCallingComplete.class,
                ViewReferencingComplete.class,
                ViewCallingOnStage.class,
                ViewCallingOnProgress.class,
                ViewCallingControl.class,
                ViewReadingAndCancelling.class,
                UnrelatedSameNames.class,
                DownloadTask.class,
                DownloadTask.Control.class,
                DownloadTelemetry.class,
                DownloadListener.class,
                DownloadListener.DownloadProgress.class);

        assertViolation(fixtures, ViewCallingComplete.class, "complete");
        assertViolation(fixtures, ViewReferencingComplete.class, "complete");
        assertViolation(fixtures, ViewCallingOnStage.class, "onStage");
        assertViolation(fixtures, ViewCallingOnProgress.class, "onProgress");
        assertViolation(fixtures, ViewCallingControl.class, "tryStart");
        assertNoViolation(fixtures, ViewReadingAndCancelling.class);
        assertNoViolation(fixtures, UnrelatedSameNames.class);
    }

    @Test
    void viewModelsDoNotReadBackendPolicyStoreOrSettingsService() {
        ArchRule noPolicyStore = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.front.viewmodel..")
                .should().dependOnClassesThat().haveFullyQualifiedName(
                        "org.chs.camlauncher.backend.download.DownloadPolicyStore")
                .because("ViewModel 只能使用前端已捕获的 DownloadTaskSnapshot，不能读取后端默认策略");
        ArchRule noSettingsService = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.front.viewmodel..")
                .should().dependOnClassesThat().haveFullyQualifiedName(
                        "org.chs.camlauncher.backend.settings.SettingsService")
                .because("ViewModel 不能直接读写后端设置服务");

        noPolicyStore.check(classes);
        noSettingsService.check(classes);
    }

    @Test
    void taskAndDownloadViewModelsDoNotCreateExecutionPools() {
        String[] packages = {
                "org.chs.camlauncher.front.task..",
                "org.chs.camlauncher.front.viewmodel.download.."
        };
        for (String forbidden : new String[]{
                "java.util.concurrent.ExecutorService",
                "java.util.concurrent.Executors",
                "java.util.concurrent.ScheduledExecutorService",
                "java.util.concurrent.ThreadPoolExecutor"}) {
            noClasses().that().resideInAnyPackage(packages)
                    .should().dependOnClassesThat().haveFullyQualifiedName(forbidden)
                    .because("下载执行必须统一由 FrontendServices 的单线程 downloadExecutor 承担")
                    .check(classes);
        }
    }

    private static ArchRule policyStoreRule(DescribedPredicate<JavaClass> types) {
        return noClasses()
                .that(types)
                .should().dependOnClassesThat().haveFullyQualifiedName(
                        "org.chs.camlauncher.backend.download.DownloadPolicyStore")
                .because("纯状态规则不得依赖后端策略 Store");
    }

    private static DescribedPredicate<JavaAccess<?>> taskStateWrites() {
        return DescribedPredicate.describe(
                "写入下载任务状态或遥测展示的方法/方法引用",
                access -> {
                    String owner = access.getTarget().getOwner().getName();
                    String name = access.getTarget().getName();
                    if (DOWNLOAD_TASK_CONTROL.equals(owner)) {
                        return true;
                    }
                    if (DOWNLOAD_TASK.equals(owner)) {
                        return Set.of("attach", "complete", "fail", "markCancelled").contains(name);
                    }
                    if (DOWNLOAD_TELEMETRY.equals(owner)) {
                        return Set.of("markCompleted", "markFailed", "markCancelled",
                                "tryMarkCompleted", "tryMarkFailed", "tryMarkCancelled",
                                "onProgress", "onSummary", "onPlanRetry", "onStage").contains(name);
                    }
                    return false;
                });
    }

    private static void assertViolation(JavaClasses fixtures, Class<?> fixture,
                                        String expectedTarget) {
        EvaluationResult result = viewAccessRule(fixture).evaluate(fixtures);
        assertTrue(result.hasViolation(),
                "应拦截 " + fixture.getSimpleName() + ": " + result.getFailureReport());
        assertTrue(result.getFailureReport().toString().contains(expectedTarget),
                "违规报告应包含 " + expectedTarget + ": " + result.getFailureReport());
    }

    private static void assertNoViolation(JavaClasses fixtures, Class<?> fixture) {
        EvaluationResult result = viewAccessRule(fixture).evaluate(fixtures);
        assertFalse(result.hasViolation(),
                "不应拦截 " + fixture.getSimpleName() + ": " + result.getFailureReport());
    }

    private static ArchRule viewAccessRule(Class<?> fixture) {
        return noClasses()
                .that().haveFullyQualifiedName(fixture.getName())
                .should().accessTargetWhere(taskStateWrites())
                .because("隔离夹具验证 View 不得写入任务状态或遥测阶段");
    }

    static final class PolicyStoreDependentFixture {
        @SuppressWarnings("unused")
        private DownloadPolicyStore store;
    }

    static final class ViewCallingComplete {
        void run(DownloadTask task) {
            task.complete();
        }
    }

    static final class ViewReferencingComplete {
        Runnable run(DownloadTask task) {
            return task::complete;
        }
    }

    static final class ViewCallingOnStage {
        void run(DownloadTelemetry telemetry) {
            telemetry.onStage("probe");
        }
    }

    static final class ViewCallingOnProgress {
        void run(DownloadTelemetry telemetry) {
            telemetry.onProgress(new DownloadListener.DownloadProgress("probe", 0, 1));
        }
    }

    static final class ViewCallingControl {
        void run(DownloadTask.Control control) {
            control.tryStart();
        }
    }

    static final class ViewReadingAndCancelling {
        void run(DownloadTask task) {
            DownloadTelemetry.Snapshot snapshot = task.snapshot();
            if (snapshot.isActive() || task.isRunning()) {
                task.state();
            }
            task.isTerminal();
            task.canCancel();
            task.cancel();
            Runnable listener = () -> {
            };
            task.addListener(listener);
            task.removeListener(listener);
        }
    }

    static final class UnrelatedSameNames {
        void complete() {
        }

        void onStage(String value) {
        }

        void onProgress() {
        }

        void run() {
            complete();
            onStage("probe");
            onProgress();
        }
    }

}
