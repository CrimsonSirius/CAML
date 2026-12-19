package org.chs.camlauncher.front;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * 把 README「架构约束」变成可执行的断言。
 *
 * <p>这些边界此前只靠代码评审维持：一次误加的 {@code Files.write} 或 {@code javafx}
 * import 不会被任何测试发现。这里放在 CAMLFront 的测试里，因为它能同时看到后端、UI
 * 与前端模块的字节码。</p>
 */
class ArchitectureBoundaryTest {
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
        ArchRule noStore = noClasses()
                .that().resideInAnyPackage(
                        "org.chs.camlauncher.backend.download..",
                        "org.chs.camlauncher.backend.instance.install..",
                        "org.chs.camlauncher.backend.launch..",
                        "org.chs.camlauncher.backend.loader..",
                        "org.chs.camlauncher.backend.metadata..",
                        "org.chs.camlauncher.backend.mod..",
                        "org.chs.camlauncher.backend.modpack..")
                .should().dependOnClassesThat().haveFullyQualifiedName(
                        "org.chs.camlauncher.backend.download.DownloadPolicyStore")
                .because("DownloadTaskSnapshot 必须在入口捕获后显式传递，执行组件不得在任务中途读取 Store");

        ArchRule noSettings = noClasses()
                .that().resideInAnyPackage(
                        "org.chs.camlauncher.backend.download..",
                        "org.chs.camlauncher.backend.instance.install..",
                        "org.chs.camlauncher.backend.launch..",
                        "org.chs.camlauncher.backend.loader..",
                        "org.chs.camlauncher.backend.metadata..",
                        "org.chs.camlauncher.backend.mod..",
                        "org.chs.camlauncher.backend.modpack..")
                .should().dependOnClassesThat().haveFullyQualifiedName(
                        "org.chs.camlauncher.backend.settings.SettingsService")
                .because("设置只允许 Facade 读写，下载执行组件必须使用调用方传入的快照");

        noStore.check(classes);
        noSettings.check(classes);
    }

}
