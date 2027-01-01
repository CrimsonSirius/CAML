package org.chs.camlauncher.front;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.stream.Collectors;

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
    private static final String FRONTEND_SERVICES =
            "org.chs.camlauncher.front.model.FrontendServices";
    private static final String LEGACY_DOWNLOAD_RUN =
            "org.chs.camlauncher.front.model.FrontendServices$LegacyDownloadRun";
    private static final String MANAGED_DOWNLOAD =
            "org.chs.camlauncher.front.model.ManagedDownload";
    private static final String LEGACY_DOWNLOAD_ADAPTER =
            "org.chs.camlauncher.front.model.LegacyDownloadAdapter";
    private static final String DOWNLOAD_TASK_RUNNER =
            "org.chs.camlauncher.front.viewmodel.download.DownloadTaskRunner";
    private static final String EXECUTOR_SERVICE = "java.util.concurrent.ExecutorService";
    private static final String EXECUTOR = "java.util.concurrent.Executor";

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
        assertTrue(classes.contain(FRONTEND_SERVICES), "ArchUnit 未导入 FrontendServices");
        assertTrue(classes.contain(MANAGED_DOWNLOAD), "ArchUnit 未导入 ManagedDownload");
        assertTrue(classes.contain(LEGACY_DOWNLOAD_ADAPTER), "ArchUnit 未导入 LegacyDownloadAdapter");

        JavaClass channel = classes.get(DOWNLOAD_CHANNEL);
        assertTrue(channel.getMethods().stream()
                        .anyMatch(method -> "submit".equals(method.getName())),
                "DownloadChannel 应保留统一 submit 入口");

        List<String> executeOrigins = channel.getMethodCallsFromSelf().stream()
                .filter(call -> callsExecutorMethod(call, "execute"))
                .map(call -> call.getOrigin().getName())
                .toList();
        assertEquals(List.of("submit"), executeOrigins,
                "DownloadChannel 应仅在 submit 中保留一个物理 executor.execute 提交位置");

        assertTrue(channel.getMethodCallsFromSelf().stream()
                        .noneMatch(call -> callsExecutorMethod(call, "submit")),
                "DownloadChannel 不得通过 executor.submit 再次包装 Entry");

        for (String forbidden : new String[]{
                "java.util.concurrent.Executors",
                "java.util.concurrent.ThreadPoolExecutor",
                "java.util.concurrent.ScheduledThreadPoolExecutor",
                "java.util.concurrent.ForkJoinPool"}) {
            noClasses().that().haveFullyQualifiedName(DOWNLOAD_CHANNEL)
                    .should().dependOnClassesThat().haveFullyQualifiedName(forbidden)
                    .because("DownloadChannel 不得自行创建下载执行器")
                    .check(classes);
        }
    }

    @Test
    void downloadExecutorFieldsOnlyAllowAuthorizedProductionAccesses() {
        assertTrue(classes.contain(FRONTEND_SERVICES), "ArchUnit 未导入 FrontendServices");
        assertTrue(classes.contain(DOWNLOAD_CHANNEL), "ArchUnit 未导入 DownloadChannel");
        assertTrue(classes.get(FRONTEND_SERVICES).tryGetField("downloadExecutor").isPresent(),
                "FrontendServices.downloadExecutor 应真实存在");
        assertTrue(classes.get(DOWNLOAD_CHANNEL).tryGetField("executor").isPresent(),
                "DownloadChannel.executor 应真实存在");

        ProtectedFieldAccessScan scan = scanProtectedDownloadExecutorAccesses(
                classes, FRONTEND_SERVICES, DOWNLOAD_CHANNEL);
        assertEquals(List.of(), scan.violations(),
                "生产代码存在未授权的下载执行器字段访问: " + scan.violations());

        Set<String> frontendOrigins = scan.allowedAccesses().stream()
                .filter(access -> FRONTEND_SERVICES.equals(access.getTarget().getOwner().getName()))
                .map(access -> access.getOrigin().getName())
                .collect(Collectors.toSet());
        assertEquals(Set.of("<init>", "shutdownDownloadChannel"), frontendOrigins,
                "FrontendServices.downloadExecutor 的合法来源方法集合发生变化");
        assertTrue(scan.allowedAccesses().stream().anyMatch(access ->
                        FRONTEND_SERVICES.equals(access.getTarget().getOwner().getName())
                                && "<init>".equals(access.getOrigin().getName())
                                && access.getAccessType() == JavaFieldAccess.AccessType.SET),
                "FrontendServices 构造器应保留合法的 downloadExecutor 初始化写入");
        assertTrue(scan.allowedAccesses().stream().anyMatch(access ->
                        FRONTEND_SERVICES.equals(access.getTarget().getOwner().getName())
                                && "<init>".equals(access.getOrigin().getName())
                                && access.getAccessType() == JavaFieldAccess.AccessType.GET),
                "FrontendServices 构造器应保留合法的 downloadExecutor 读取并传入 DownloadChannel");
        assertTrue(scan.allowedAccesses().stream().anyMatch(access ->
                        FRONTEND_SERVICES.equals(access.getTarget().getOwner().getName())
                                && "shutdownDownloadChannel".equals(access.getOrigin().getName())
                                && access.getAccessType() == JavaFieldAccess.AccessType.GET),
                "FrontendServices.shutdownDownloadChannel 应保留合法的 downloadExecutor 读取");

        Set<String> channelOrigins = scan.allowedAccesses().stream()
                .filter(access -> DOWNLOAD_CHANNEL.equals(access.getTarget().getOwner().getName()))
                .map(access -> access.getOrigin().getName())
                .collect(Collectors.toSet());
        assertEquals(Set.of("<init>", "submit"), channelOrigins,
                "DownloadChannel.executor 的合法来源方法集合发生变化");
        assertTrue(scan.allowedAccesses().stream().anyMatch(access ->
                        DOWNLOAD_CHANNEL.equals(access.getTarget().getOwner().getName())
                                && "<init>".equals(access.getOrigin().getName())
                                && access.getAccessType() == JavaFieldAccess.AccessType.SET),
                "DownloadChannel 构造器应保留合法的 executor 初始化写入");
        assertTrue(scan.allowedAccesses().stream().anyMatch(access ->
                        DOWNLOAD_CHANNEL.equals(access.getTarget().getOwner().getName())
                                && "submit".equals(access.getOrigin().getName())
                                && access.getAccessType() == JavaFieldAccess.AccessType.GET),
                "DownloadChannel.submit 应保留合法的 executor 读取");
    }

    @Test
    void downloadExecutorFieldAccessFixturesCatchUnauthorizedSources() {
        JavaClasses fixtures = new ClassFileImporter().importClasses(
                FrontendExecutorFieldFixture.class,
                ExternalFrontendExecutorFieldAccessFixture.class,
                ChannelExecutorFieldFixture.class);
        assertFixturesImported(fixtures,
                FrontendExecutorFieldFixture.class,
                ExternalFrontendExecutorFieldAccessFixture.class,
                ChannelExecutorFieldFixture.class);
        String frontendFixture = FrontendExecutorFieldFixture.class.getName();
        String externalFrontendFixture = ExternalFrontendExecutorFieldAccessFixture.class.getName();
        String channelFixture = ChannelExecutorFieldFixture.class.getName();
        ProtectedFieldAccessScan scan = scanProtectedDownloadExecutorAccesses(
                fixtures, frontendFixture, channelFixture);

        JavaClasses unrelatedSameNames = new ClassFileImporter().importClasses(
                UnrelatedSameNamedExecutorFieldsFixture.class);
        assertFixturesImported(unrelatedSameNames, UnrelatedSameNamedExecutorFieldsFixture.class);
        ProtectedFieldAccessScan unrelatedScan = scanProtectedDownloadExecutorAccesses(
                unrelatedSameNames, FRONTEND_SERVICES, DOWNLOAD_CHANNEL);

        JavaClasses nonDownloadExecutors = new ClassFileImporter().importClasses(
                AllowedNonDownloadExecutorsFixture.class,
                AllowedNonDownloadExecutorsFixture.CustomExecutor.class);
        assertFixturesImported(nonDownloadExecutors,
                AllowedNonDownloadExecutorsFixture.class,
                AllowedNonDownloadExecutorsFixture.CustomExecutor.class);
        ProtectedFieldAccessScan nonDownloadScan = scanProtectedDownloadExecutorAccesses(
                nonDownloadExecutors, frontendFixture, channelFixture);

        assertAll("受保护下载执行器字段访问夹具",
                () -> assertEquals(List.of(), violationsForOrigin(scan, frontendFixture, "<init>"),
                        "T01/T02 合法构造器初始化与读取不得误报"),
                () -> assertEquals(List.of(),
                        violationsForOrigin(scan, frontendFixture, "shutdownDownloadChannel"),
                        "T03 合法关闭方法读取不得误报"),
                () -> assertEquals(List.of(), violationsForOrigin(scan, channelFixture, "<init>"),
                        "T04 DownloadChannel 构造器初始化不得误报"),
                () -> assertEquals(List.of(), violationsForOrigin(scan, channelFixture, "submit"),
                        "T05 DownloadChannel.submit 读取不得误报"),
                () -> assertSingleFieldAccessViolation(scan,
                        frontendFixture, "downloadExecutor", frontendFixture, "execute",
                        JavaFieldAccess.AccessType.GET),
                () -> assertSingleFieldAccessViolation(scan,
                        frontendFixture, "downloadExecutor", frontendFixture, "submit",
                        JavaFieldAccess.AccessType.GET),
                () -> assertSingleFieldAccessViolation(scan,
                        frontendFixture, "downloadExecutor", frontendFixture, "asExecutor",
                        JavaFieldAccess.AccessType.GET),
                () -> assertSingleFieldAccessViolation(scan,
                        frontendFixture, "downloadExecutor", frontendFixture, "asExecutorService",
                        JavaFieldAccess.AccessType.GET),
                () -> assertSingleFieldAccessViolation(scan,
                        frontendFixture, "downloadExecutor", frontendFixture, "returnField",
                        JavaFieldAccess.AccessType.GET),
                () -> assertSingleFieldAccessViolation(scan,
                        frontendFixture, "downloadExecutor", frontendFixture, "passToOther",
                        JavaFieldAccess.AccessType.GET),
                () -> assertSingleFieldAccessViolation(scan,
                        frontendFixture, "downloadExecutor", frontendFixture, "replaceDownloadExecutor",
                        JavaFieldAccess.AccessType.SET),
                () -> assertSingleFieldAccessViolation(scan,
                        frontendFixture, "downloadExecutor", externalFrontendFixture, "read",
                        JavaFieldAccess.AccessType.GET),
                () -> assertSingleFieldAccessViolation(scan,
                        channelFixture, "executor", channelFixture, "run",
                        JavaFieldAccess.AccessType.GET),
                () -> assertSingleFieldAccessViolation(scan,
                        channelFixture, "executor", channelFixture, "replaceExecutor",
                        JavaFieldAccess.AccessType.SET),
                () -> assertEquals(List.of(), unrelatedScan.violations(),
                        "T13/T14 无关类同名字段不得被精确 owner 规则误报"),
                () -> assertEquals(List.of(), nonDownloadScan.violations(),
                        "T15–T18 非下载执行器与自定义 execute 调用不得误报"));
    }

    @Test
    void legacyDownloadInternalMechanismsStayDeleted() {
        assertTrue(classes.contain(FRONTEND_SERVICES), "ArchUnit 未导入 FrontendServices");
        assertTrue(classes.contain(DOWNLOAD_CHANNEL), "ArchUnit 未导入 DownloadChannel");
        assertTrue(classes.contain(LEGACY_DOWNLOAD_ADAPTER), "ArchUnit 未导入 LegacyDownloadAdapter");
        assertFalse(classes.contain(LEGACY_DOWNLOAD_RUN),
                "FrontendServices.LegacyDownloadRun 不得恢复");
        assertEquals(List.of(), legacyDownloadMechanismViolations(
                        classes, Set.of(FRONTEND_SERVICES, DOWNLOAD_CHANNEL, LEGACY_DOWNLOAD_ADAPTER)),
                "下载相关实现不得恢复旧 attachFuture 方法或 futureCancelRequested 字段");
    }

    @Test
    void legacyMechanismRuleStaysScopedToDownloadImplementations() {
        JavaClasses related = new ClassFileImporter().importClasses(
                DownloadRelatedLegacyMechanismFixture.class);
        assertFixturesImported(related, DownloadRelatedLegacyMechanismFixture.class);
        List<String> detected = legacyDownloadMechanismViolations(
                related, Set.of(DownloadRelatedLegacyMechanismFixture.class.getName()));
        assertEquals(2, detected.size(),
                "下载相关夹具应同时命中 attachFuture 与 futureCancelRequested: " + detected);
        assertTrue(detected.stream().anyMatch(item -> item.contains("attachFuture")),
                "应检测 attachFuture: " + detected);
        assertTrue(detected.stream().anyMatch(item -> item.contains("futureCancelRequested")),
                "应检测 futureCancelRequested: " + detected);

        JavaClasses unrelated = new ClassFileImporter().importClasses(
                UnrelatedLegacyMechanismNamesFixture.class);
        assertFixturesImported(unrelated, UnrelatedLegacyMechanismNamesFixture.class);
        assertEquals(List.of(), legacyDownloadMechanismViolations(
                        unrelated, Set.of(FRONTEND_SERVICES, DOWNLOAD_CHANNEL, LEGACY_DOWNLOAD_ADAPTER)),
                "无关类型使用同名方法或字段不得被下载专属防恢复规则误报");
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

    private static boolean callsExecutorMethod(JavaAccess<?> access, String methodName) {
        String owner = access.getTarget().getOwner().getName();
        return (EXECUTOR_SERVICE.equals(owner) || EXECUTOR.equals(owner))
                && methodName.equals(access.getTarget().getName());
    }

    private record FieldAccessKey(
            String originOwner,
            String originMethod,
            JavaFieldAccess.AccessType accessType) {
    }

    private record ProtectedFieldRule(
            String targetOwner,
            String fieldName,
            Set<FieldAccessKey> allowedAccesses) {
    }

    private record ProtectedFieldAccessViolation(
            String targetOwner,
            String fieldName,
            String originOwner,
            String originMethod,
            JavaFieldAccess.AccessType accessType,
            String sourceLocation) {
        @Override
        public String toString() {
            return "target=" + targetOwner + "." + fieldName
                    + ", origin=" + originOwner + "." + originMethod
                    + ", access=" + accessType
                    + ", location=" + sourceLocation;
        }
    }

    private record ProtectedFieldAccessScan(
            List<ProtectedFieldAccessViolation> violations,
            List<JavaFieldAccess> allowedAccesses) {
    }

    private static ProtectedFieldRule frontendDownloadExecutorRule(String owner) {
        return new ProtectedFieldRule(owner, "downloadExecutor", Set.of(
                new FieldAccessKey(owner, "<init>", JavaFieldAccess.AccessType.GET),
                new FieldAccessKey(owner, "<init>", JavaFieldAccess.AccessType.SET),
                new FieldAccessKey(owner, "shutdownDownloadChannel",
                        JavaFieldAccess.AccessType.GET)));
    }

    private static ProtectedFieldRule downloadChannelExecutorRule(String owner) {
        return new ProtectedFieldRule(owner, "executor", Set.of(
                new FieldAccessKey(owner, "<init>", JavaFieldAccess.AccessType.SET),
                new FieldAccessKey(owner, "submit", JavaFieldAccess.AccessType.GET)));
    }

    private static ProtectedFieldAccessScan scanProtectedDownloadExecutorAccesses(
            JavaClasses javaClasses, String frontendServicesOwner, String downloadChannelOwner) {
        return scanProtectedFieldAccesses(javaClasses, List.of(
                frontendDownloadExecutorRule(frontendServicesOwner),
                downloadChannelExecutorRule(downloadChannelOwner)));
    }

    private static ProtectedFieldAccessScan scanProtectedFieldAccesses(
            JavaClasses javaClasses, List<ProtectedFieldRule> rules) {
        List<ProtectedFieldAccessViolation> violations = new ArrayList<>();
        List<JavaFieldAccess> allowedAccesses = new ArrayList<>();
        for (JavaClass javaClass : javaClasses) {
            for (JavaFieldAccess access : javaClass.getFieldAccessesFromSelf()) {
                ProtectedFieldRule rule = matchingProtectedFieldRule(access, rules);
                if (rule == null) {
                    continue;
                }
                FieldAccessKey key = new FieldAccessKey(
                        access.getOriginOwner().getName(),
                        access.getOrigin().getName(),
                        access.getAccessType());
                if (rule.allowedAccesses().contains(key)) {
                    allowedAccesses.add(access);
                } else {
                    violations.add(new ProtectedFieldAccessViolation(
                            access.getTarget().getOwner().getName(),
                            access.getTarget().getName(),
                            access.getOriginOwner().getName(),
                            access.getOrigin().getName(),
                            access.getAccessType(),
                            access.getSourceCodeLocation().toString()));
                }
            }
        }
        return new ProtectedFieldAccessScan(
                List.copyOf(violations), List.copyOf(allowedAccesses));
    }

    private static ProtectedFieldRule matchingProtectedFieldRule(
            JavaFieldAccess access, List<ProtectedFieldRule> rules) {
        String targetOwner = access.getTarget().getOwner().getName();
        String fieldName = access.getTarget().getName();
        for (ProtectedFieldRule rule : rules) {
            if (rule.targetOwner().equals(targetOwner) && rule.fieldName().equals(fieldName)) {
                return rule;
            }
        }
        return null;
    }

    private static List<ProtectedFieldAccessViolation> violationsForOrigin(
            ProtectedFieldAccessScan scan, String originOwner, String originMethod) {
        return scan.violations().stream()
                .filter(violation -> originOwner.equals(violation.originOwner())
                        && originMethod.equals(violation.originMethod()))
                .toList();
    }

    private static void assertSingleFieldAccessViolation(
            ProtectedFieldAccessScan scan, String targetOwner, String targetField,
            String originOwner, String originMethod, JavaFieldAccess.AccessType accessType) {
        List<ProtectedFieldAccessViolation> matches = scan.violations().stream()
                .filter(violation -> targetOwner.equals(violation.targetOwner())
                        && targetField.equals(violation.fieldName())
                        && originOwner.equals(violation.originOwner())
                        && originMethod.equals(violation.originMethod())
                        && accessType == violation.accessType())
                .toList();
        assertEquals(1, matches.size(),
                "应且仅应记录一个违规: target=" + targetOwner + "." + targetField
                        + ", origin=" + originOwner + "." + originMethod
                        + ", access=" + accessType
                        + "; actual=" + scan.violations());
        assertTrue(matches.get(0).sourceLocation().contains("ArchitectureBoundaryTest.java"),
                "违规报告应包含源文件位置: " + matches.get(0));
    }

    private static List<String> legacyDownloadMechanismViolations(
            JavaClasses javaClasses, Set<String> rootTypes) {
        List<String> violations = new ArrayList<>();
        for (JavaClass javaClass : javaClasses) {
            if (rootTypes.stream()
                    .noneMatch(rootType -> isTypeOrNested(javaClass.getName(), rootType))) {
                continue;
            }
            if (javaClass.getMethods().stream()
                    .anyMatch(method -> "attachFuture".equals(method.getName()))) {
                violations.add(javaClass.getName() + "#attachFuture()");
            }
            if (javaClass.getFields().stream()
                    .anyMatch(field -> "futureCancelRequested".equals(field.getName()))) {
                violations.add(javaClass.getName() + "#futureCancelRequested");
            }
        }
        return List.copyOf(violations);
    }

    private static boolean isTypeOrNested(String typeName, String rootType) {
        return typeName.equals(rootType) || typeName.startsWith(rootType + "$");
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

    static final class FrontendExecutorFieldFixture {
        ExecutorService downloadExecutor;

        FrontendExecutorFieldFixture(ExecutorService downloadExecutor) {
            this.downloadExecutor = downloadExecutor;
            consume(this.downloadExecutor);
        }

        void shutdownDownloadChannel() {
            downloadExecutor.shutdown();
        }

        void execute(Runnable job) {
            downloadExecutor.execute(job);
        }

        void submit(Runnable job) {
            downloadExecutor.submit(job);
        }

        Executor asExecutor() {
            Executor executor = downloadExecutor;
            return executor;
        }

        ExecutorService asExecutorService(Runnable job) {
            ExecutorService alias = downloadExecutor;
            alias.submit(job);
            return alias;
        }

        ExecutorService returnField() {
            return downloadExecutor;
        }

        void passToOther() {
            consume(downloadExecutor);
        }

        void replaceDownloadExecutor(ExecutorService replacement) {
            this.downloadExecutor = replacement;
        }

        private static void consume(ExecutorService executor) {
        }
    }

    static final class ExternalFrontendExecutorFieldAccessFixture {
        ExecutorService read(FrontendExecutorFieldFixture fixture) {
            return fixture.downloadExecutor;
        }
    }

    static final class ChannelExecutorFieldFixture {
        ExecutorService executor;

        ChannelExecutorFieldFixture(ExecutorService executor) {
            this.executor = executor;
        }

        void submit(Runnable job) {
            executor.execute(job);
        }

        void run(Runnable job) {
            executor.execute(job);
        }

        void replaceExecutor(ExecutorService replacement) {
            this.executor = replacement;
        }
    }

    static final class UnrelatedSameNamedExecutorFieldsFixture {
        ExecutorService downloadExecutor;
        ExecutorService executor;

        void run(Runnable job) {
            downloadExecutor.execute(job);
            executor.submit(job);
        }
    }

    static final class AllowedNonDownloadExecutorsFixture {
        ExecutorService checkExecutor;
        ExecutorService metadataExecutor;
        ExecutorService directoryScanExecutor;
        CustomExecutor customExecutor;

        void run(Runnable job) {
            checkExecutor.execute(job);
            metadataExecutor.submit(job);
            directoryScanExecutor.execute(job);
            customExecutor.execute(job);
        }

        static final class CustomExecutor {
            void execute(Runnable job) {
            }
        }
    }

    @SuppressWarnings("unused")
    static final class DownloadRelatedLegacyMechanismFixture {
        private boolean futureCancelRequested;

        void attachFuture() {
        }
    }

    @SuppressWarnings("unused")
    static final class UnrelatedLegacyMechanismNamesFixture {
        private boolean futureCancelRequested;

        void attachFuture() {
        }
    }

}
