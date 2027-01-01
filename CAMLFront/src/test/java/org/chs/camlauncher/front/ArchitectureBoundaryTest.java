package org.chs.camlauncher.front;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.EvaluationResult;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadPolicyStore;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.function.Consumer;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
    private static final String DOWNLOAD_LISTENER =
            "org.chs.camlauncher.backend.download.DownloadListener";
    private static final String DOWNLOAD_CHANNEL =
            "org.chs.camlauncher.front.model.DownloadChannel";
    private static final String MANAGED_DOWNLOAD =
            "org.chs.camlauncher.front.model.ManagedDownload";
    private static final String LEGACY_DOWNLOAD_ADAPTER =
            "org.chs.camlauncher.front.model.LegacyDownloadAdapter";
    private static final String DOWNLOAD_TASK_RUNNER =
            "org.chs.camlauncher.front.viewmodel.download.DownloadTaskRunner";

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
        assertTrue(classes.contain(DOWNLOAD_LISTENER), "ArchUnit 未导入 DownloadListener");

        ArchRule rule = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.front.view..")
                .should().accessTargetWhere(taskStateWrites())
                .because("View 只能读取快照并发起取消请求，状态写操作必须由生命周期或受管执行器完成");

        rule.check(classes);
    }

    @Test
    void productionDownloadArchitectureTypesAreImported() {
        String[] requiredTypes = {
                DOWNLOAD_TASK,
                DOWNLOAD_TASK_CONTROL,
                DOWNLOAD_TELEMETRY,
                DOWNLOAD_LISTENER,
                DOWNLOAD_CHANNEL,
                MANAGED_DOWNLOAD,
                LEGACY_DOWNLOAD_ADAPTER,
                DOWNLOAD_TASK_RUNNER,
                "org.chs.camlauncher.front.task.DownloadTaskState",
                "org.chs.camlauncher.front.task.DownloadTaskLifecycle",
                "org.chs.camlauncher.front.task.DownloadTaskTransitions",
                "org.chs.camlauncher.front.view.tasks.TasksView",
                "org.chs.camlauncher.front.view.download.DownloadProgressView",
                "org.chs.camlauncher.front.view.content.ModDetailView",
                "org.chs.camlauncher.front.view.instance.ManageInstancesView",
                "org.chs.camlauncher.front.view.settings.JavaManagementView"
        };
        for (String type : requiredTypes) {
            assertTrue(classes.contain(type), "ArchUnit 未导入生产类型 " + type);
        }
    }

    @Test
    void downloadTaskRunnerStaysPackagePrivateWithOnlyManagedStart() {
        assertTrue(classes.contain(DOWNLOAD_TASK_RUNNER), "ArchUnit 未导入 DownloadTaskRunner");
        JavaClass runner = classes.get(DOWNLOAD_TASK_RUNNER);
        assertTrue(runner.getModifiers().contains(JavaModifier.FINAL),
                "DownloadTaskRunner 应保持 final");
        assertFalse(runner.getModifiers().contains(JavaModifier.PUBLIC),
                "DownloadTaskRunner 不应成为 public API");
        assertEquals("org.chs.camlauncher.front.viewmodel.download", runner.getPackageName(),
                "DownloadTaskRunner 应保持在下载 ViewModel 包内");
        assertTrue(runner.getMethods().stream()
                        .anyMatch(method -> "startManaged".equals(method.getName())),
                "DownloadTaskRunner 应保留 startManaged");
        assertFalse(runner.getMethods().stream()
                        .anyMatch(method -> "start".equals(method.getName())),
                "DownloadTaskRunner.start 不得恢复");
        assertFalse(classes.contain(DOWNLOAD_TASK_RUNNER + "$Start"),
                "DownloadTaskRunner.Start 不得恢复");

        noClasses().that().resideInAPackage("org.chs.camlauncher.front.view..")
                .should().dependOnClassesThat().haveFullyQualifiedName(DOWNLOAD_TASK_RUNNER)
                .because("View 只能调用 ViewModel 公共命令，不得直接访问或启动包内 DownloadTaskRunner")
                .check(classes);
    }

    @Test
    void downloadTransportClassesStayFreeOfViewAndSceneDependencies() {
        DescribedPredicate<JavaClass> transportTypes = DescribedPredicate.describe(
                "统一下载通道与旧任务适配器",
                type -> Set.of(DOWNLOAD_CHANNEL, LEGACY_DOWNLOAD_ADAPTER).contains(type.getName()));
        noClasses().that(transportTypes)
                .should().dependOnClassesThat().resideInAnyPackage(
                        "javafx.scene..", "javafx.stage..", "org.chs.camlauncher.front.view..")
                .because("下载通道和旧任务适配器只负责执行与关闭裁决，不得依赖 JavaFX Scene 或 View")
                .check(classes);
    }

    @Test
    void managedAndLegacyDownloadsDoNotCreateExecutors() {
        DescribedPredicate<JavaClass> downloadImplementations = DescribedPredicate.describe(
                "受管与旧任务下载实现",
                type -> Set.of(MANAGED_DOWNLOAD, LEGACY_DOWNLOAD_ADAPTER).contains(type.getName()));
        for (String forbidden : new String[]{
                "java.util.concurrent.Executors",
                "java.util.concurrent.ThreadPoolExecutor",
                "java.util.concurrent.ScheduledThreadPoolExecutor",
                "java.util.concurrent.ForkJoinPool"}) {
            noClasses().that(downloadImplementations)
                    .should().dependOnClassesThat().haveFullyQualifiedName(forbidden)
                    .because("受管与旧任务实现不得自行创建执行器，物理提交统一由 DownloadChannel 承担")
                    .check(classes);
        }
    }

    @Test
    void legacyAdapterDoesNotCreateDownloadTasks() {
        noClasses().that().haveFullyQualifiedName(LEGACY_DOWNLOAD_ADAPTER)
                .should().accessTargetWhere(downloadTaskCreation())
                .because("旧任务入口不得创建可见 DownloadTask 或获取受管控制权限")
                .check(classes);
    }

    @Test
    void downloadChannelIsTheOnlyFrontExecutorExecuteSubmissionPoint() {
        assertTrue(classes.contain(DOWNLOAD_CHANNEL), "ArchUnit 未导入 DownloadChannel");
        DescribedPredicate<JavaAccess<?>> executorExecute = DescribedPredicate.describe(
                "调用 ExecutorService.execute",
                access -> "java.util.concurrent.ExecutorService".equals(
                        access.getTarget().getOwner().getName())
                        && "execute".equals(access.getTarget().getName()));
        DescribedPredicate<JavaClass> frontClassesExceptChannel = DescribedPredicate.describe(
                "除 DownloadChannel 外的前端类",
                type -> type.getPackageName().startsWith("org.chs.camlauncher.front")
                        && !DOWNLOAD_CHANNEL.equals(type.getName()));
        noClasses().that(frontClassesExceptChannel)
                .should().accessTargetWhere(executorExecute)
                .because("前端下载物理提交只能由 DownloadChannel 调用 executor.execute")
                .check(classes);

        JavaClass channel = classes.get(DOWNLOAD_CHANNEL);
        long executeCalls = channel.getMethodCallsFromSelf().stream()
                .filter(executorExecute::test)
                .count();
        assertEquals(1, executeCalls,
                "DownloadChannel 应仅保留一个物理 executor.execute 提交位置");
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
    void viewAccessRuleCatchesDownloadListenerWritesAndDownloadTaskCreation() {
        JavaClasses fixtures = new ClassFileImporter().importClasses(
                ViewCallingListenerOnProgress.class,
                ViewCallingListenerOnSummary.class,
                ViewCallingListenerOnPlanRetry.class,
                ViewCallingListenerOnStageString.class,
                ViewCallingListenerOnStageObject.class,
                ViewCallingListenerNotifyStageString.class,
                ViewCallingListenerNotifyStageObject.class,
                ViewCallingListenerNotifyPlanRetry.class,
                ViewReferencingListenerOnStage.class,
                ViewReferencingListenerNotifyPlanRetry.class,
                ViewConstructingDownloadTask.class,
                ViewCallingCreateManaged.class,
                ViewReferencingDownloadTaskConstructor.class,
                ViewReferencingCreateManaged.class,
                DownloadTask.class,
                DownloadTask.Control.class,
                DownloadTask.Managed.class,
                DownloadTelemetry.class,
                DownloadListener.class,
                DownloadListener.DownloadProgress.class,
                DownloadListener.DownloadSummary.class,
                DownloadStage.class,
                DownloadCancellationToken.class);
        assertFixturesImported(fixtures,
                ViewCallingListenerOnProgress.class,
                ViewCallingListenerOnSummary.class,
                ViewCallingListenerOnPlanRetry.class,
                ViewCallingListenerOnStageString.class,
                ViewCallingListenerOnStageObject.class,
                ViewCallingListenerNotifyStageString.class,
                ViewCallingListenerNotifyStageObject.class,
                ViewCallingListenerNotifyPlanRetry.class,
                ViewReferencingListenerOnStage.class,
                ViewReferencingListenerNotifyPlanRetry.class,
                ViewConstructingDownloadTask.class,
                ViewCallingCreateManaged.class,
                ViewReferencingDownloadTaskConstructor.class,
                ViewReferencingCreateManaged.class);

        assertAll("下载接口写入与任务创建违规夹具",
                () -> assertViolationForTarget(fixtures, ViewCallingListenerOnProgress.class,
                        DOWNLOAD_LISTENER, "onProgress"),
                () -> assertViolationForTarget(fixtures, ViewCallingListenerOnSummary.class,
                        DOWNLOAD_LISTENER, "onSummary"),
                () -> assertViolationForTarget(fixtures, ViewCallingListenerOnPlanRetry.class,
                        DOWNLOAD_LISTENER, "onPlanRetry"),
                () -> assertViolationForTarget(fixtures, ViewCallingListenerOnStageString.class,
                        DOWNLOAD_LISTENER, "onStage"),
                () -> assertViolationForTarget(fixtures, ViewCallingListenerOnStageObject.class,
                        DOWNLOAD_LISTENER, "onStage"),
                () -> assertViolationForTarget(fixtures, ViewCallingListenerNotifyStageString.class,
                        DOWNLOAD_LISTENER, "notifyStage"),
                () -> assertViolationForTarget(fixtures, ViewCallingListenerNotifyStageObject.class,
                        DOWNLOAD_LISTENER, "notifyStage"),
                () -> assertViolationForTarget(fixtures, ViewCallingListenerNotifyPlanRetry.class,
                        DOWNLOAD_LISTENER, "notifyPlanRetry"),
                () -> assertViolationForTarget(fixtures, ViewReferencingListenerOnStage.class,
                        DOWNLOAD_LISTENER, "onStage"),
                () -> assertViolationForTarget(fixtures, ViewReferencingListenerNotifyPlanRetry.class,
                        DOWNLOAD_LISTENER, "notifyPlanRetry"),
                () -> assertViolationForTarget(fixtures, ViewConstructingDownloadTask.class,
                        DOWNLOAD_TASK, "<init>"),
                () -> assertViolationForTarget(fixtures, ViewCallingCreateManaged.class,
                        DOWNLOAD_TASK, "createManaged"),
                () -> assertViolationForTarget(fixtures, ViewReferencingDownloadTaskConstructor.class,
                        DOWNLOAD_TASK, "<init>"),
                () -> assertViolationForTarget(fixtures, ViewReferencingCreateManaged.class,
                        DOWNLOAD_TASK, "createManaged"));
    }

    @Test
    void viewAccessRuleAllowsReadOnlyListenerAndTaskOperations() {
        JavaClasses fixtures = new ClassFileImporter().importClasses(
                ViewReadingListenerNone.class,
                ViewPassingListenerNone.class,
                ViewCreatingListenerLambda.class,
                ViewImplementingDownloadListener.class,
                ViewReadingAndCancelling.class,
                ViewReadingTelemetrySnapshot.class,
                ViewHoldingDownloadTask.class,
                UnrelatedSameNames.class,
                DownloadTask.class,
                DownloadTask.Control.class,
                DownloadTask.Managed.class,
                DownloadTelemetry.class,
                DownloadTelemetry.Snapshot.class,
                DownloadListener.class,
                DownloadListener.DownloadProgress.class,
                DownloadListener.DownloadSummary.class,
                DownloadStage.class,
                DownloadCancellationToken.class);
        assertFixturesImported(fixtures,
                ViewReadingListenerNone.class,
                ViewPassingListenerNone.class,
                ViewCreatingListenerLambda.class,
                ViewImplementingDownloadListener.class,
                ViewReadingAndCancelling.class,
                ViewReadingTelemetrySnapshot.class,
                ViewHoldingDownloadTask.class,
                UnrelatedSameNames.class);

        assertAll("下载只读与合法回调夹具",
                () -> assertNoViolation(fixtures, ViewReadingListenerNone.class),
                () -> assertNoViolation(fixtures, ViewPassingListenerNone.class),
                () -> assertNoViolation(fixtures, ViewCreatingListenerLambda.class),
                () -> assertNoViolation(fixtures, ViewImplementingDownloadListener.class),
                () -> assertNoViolation(fixtures, ViewReadingAndCancelling.class),
                () -> assertNoViolation(fixtures, ViewReadingTelemetrySnapshot.class),
                () -> assertNoViolation(fixtures, ViewHoldingDownloadTask.class),
                () -> assertNoViolation(fixtures, UnrelatedSameNames.class));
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
                "写入下载任务状态、遥测展示、监听器接口或获取任务管理权限的方法/方法引用",
                access -> {
                    String owner = access.getTarget().getOwner().getName();
                    String name = access.getTarget().getName();
                    if (DOWNLOAD_TASK_CONTROL.equals(owner)) {
                        return true;
                    }
                    if (downloadTaskCreation().test(access)) {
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
                    if (DOWNLOAD_LISTENER.equals(owner)) {
                        return Set.of("onProgress", "onSummary", "onPlanRetry",
                                "onStage", "notifyStage", "notifyPlanRetry").contains(name);
                    }
                    return false;
                });
    }

    private static DescribedPredicate<JavaAccess<?>> downloadTaskCreation() {
        return DescribedPredicate.describe(
                "构造 DownloadTask 或通过 createManaged 获取受管控制权限",
                access -> DOWNLOAD_TASK.equals(access.getTarget().getOwner().getName())
                        && Set.of("<init>", "createManaged").contains(access.getTarget().getName()));
    }

    private static void assertViolation(JavaClasses fixtures, Class<?> fixture,
                                        String expectedTarget) {
        EvaluationResult result = viewAccessRule(fixture).evaluate(fixtures);
        assertTrue(result.hasViolation(),
                "应拦截 " + fixture.getSimpleName() + ": " + result.getFailureReport());
        assertTrue(result.getFailureReport().toString().contains(expectedTarget),
                "违规报告应包含 " + expectedTarget + ": " + result.getFailureReport());
    }

    private static void assertViolationForTarget(JavaClasses fixtures, Class<?> fixture,
                                                 String expectedOwner, String expectedMethod) {
        EvaluationResult result = viewAccessRule(fixture).evaluate(fixtures);
        String report = result.getFailureReport().toString();
        assertTrue(result.hasViolation(),
                "应拦截 " + fixture.getSimpleName() + ": " + report);
        assertTrue(report.contains(expectedOwner),
                "违规报告应包含目标类型 " + expectedOwner + ": " + report);
        assertTrue(report.contains(expectedMethod),
                "违规报告应包含目标方法 " + expectedMethod + ": " + report);
    }

    private static void assertNoViolation(JavaClasses fixtures, Class<?> fixture) {
        EvaluationResult result = viewAccessRule(fixture).evaluate(fixtures);
        assertFalse(result.hasViolation(),
                "不应拦截 " + fixture.getSimpleName() + ": " + result.getFailureReport());
    }

    private static void assertFixturesImported(JavaClasses fixtures, Class<?>... fixtureTypes) {
        for (Class<?> fixture : fixtureTypes) {
            assertTrue(fixtures.contain(fixture.getName()),
                    "ArchUnit 未导入夹具 " + fixture.getName());
        }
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

    static final class ViewCallingListenerOnProgress {
        void run(DownloadListener listener) {
            listener.onProgress(new DownloadListener.DownloadProgress("probe", 0, 1));
        }
    }

    static final class ViewCallingListenerOnSummary {
        void run(DownloadListener listener) {
            listener.onSummary(new DownloadListener.DownloadSummary(0, 1, 0, 1));
        }
    }

    static final class ViewCallingListenerOnPlanRetry {
        void run(DownloadListener listener) {
            listener.onPlanRetry();
        }
    }

    static final class ViewCallingListenerOnStageString {
        void run(DownloadListener listener) {
            listener.onStage("probe");
        }
    }

    static final class ViewCallingListenerOnStageObject {
        void run(DownloadListener listener) {
            listener.onStage(DownloadStage.of("probe"));
        }
    }

    static final class ViewCallingListenerNotifyStageString {
        void run(DownloadListener listener) {
            DownloadListener.notifyStage(listener, "probe");
        }
    }

    static final class ViewCallingListenerNotifyStageObject {
        void run(DownloadListener listener) {
            DownloadListener.notifyStage(listener, DownloadStage.of("probe"));
        }
    }

    static final class ViewCallingListenerNotifyPlanRetry {
        void run(DownloadListener listener) {
            DownloadListener.notifyPlanRetry(listener);
        }
    }

    static final class ViewReferencingListenerOnStage {
        Consumer<String> run(DownloadListener listener) {
            return listener::onStage;
        }
    }

    static final class ViewReferencingListenerNotifyPlanRetry {
        Consumer<DownloadListener> run() {
            return DownloadListener::notifyPlanRetry;
        }
    }

    static final class ViewConstructingDownloadTask {
        void run(DownloadTelemetry telemetry, DownloadCancellationToken token) {
            new DownloadTask("probe", new Object[0], "probe", telemetry, token);
        }
    }

    static final class ViewCallingCreateManaged {
        void run() {
            DownloadTask.createManaged("probe", new Object[0], "probe");
        }
    }

    @FunctionalInterface
    interface DownloadTaskConstructor {
        DownloadTask create(String titleKey, Object[] titleArgs, String subject,
                            DownloadTelemetry telemetry, DownloadCancellationToken token);
    }

    static final class ViewReferencingDownloadTaskConstructor {
        DownloadTaskConstructor run() {
            return DownloadTask::new;
        }
    }

    @FunctionalInterface
    interface ManagedTaskFactory {
        DownloadTask.Managed create(String titleKey, Object[] titleArgs, String subject);
    }

    static final class ViewReferencingCreateManaged {
        ManagedTaskFactory run() {
            return DownloadTask::createManaged;
        }
    }

    static final class ViewReadingListenerNone {
        DownloadListener run() {
            return DownloadListener.NONE;
        }
    }

    static final class ViewPassingListenerNone {
        void run() {
            consume(DownloadListener.NONE);
        }

        private static void consume(DownloadListener listener) {
        }
    }

    static final class ViewCreatingListenerLambda {
        DownloadListener run() {
            return progress -> {
            };
        }
    }

    static final class ViewImplementingDownloadListener implements DownloadListener {
        @Override
        public void onProgress(DownloadListener.DownloadProgress progress) {
        }
    }

    static final class ViewReadingTelemetrySnapshot {
        DownloadTelemetry.Snapshot read(DownloadTask task) {
            return task.snapshot();
        }

        boolean active(DownloadTelemetry.Snapshot snapshot) {
            return snapshot.isActive();
        }
    }

    static final class ViewHoldingDownloadTask {
        private DownloadTask current;

        DownloadTask current() {
            return current;
        }

        void hold(DownloadTask task) {
            current = task;
        }
    }

    static final class UnrelatedSameNames {
        void complete() {
        }

        void onStage(String value) {
        }

        void onProgress() {
        }

        void notifyStage(DownloadListener listener, String stage) {
        }

        void notifyPlanRetry(DownloadListener listener) {
        }

        void run() {
            complete();
            onStage("probe");
            onProgress();
            notifyStage(null, "probe");
            notifyPlanRetry(null);
        }
    }

}
