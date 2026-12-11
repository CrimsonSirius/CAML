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
 * import 不会被任何测试发现。这里放在 CAMLFront 的测试里，因为它是唯一同时能看到
 * 四个模块字节码的位置。</p>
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
    void languageModuleHasNoRuntimeDependencies() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.language..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "javafx..",
                        "org.chs.camlauncher.backend..",
                        "org.chs.camlauncher.front..",
                        "org.chs.camlauncher.ui..")
                .because("CAMLLanguage 只包含契约、生成器和 JSON");

        rule.check(classes);
    }

    @Test
    void versionModuleDoesNotDependOnApplicationModules() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("org.chs.camlauncher.version..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "javafx..",
                        "org.chs.camlauncher.backend..",
                        "org.chs.camlauncher.front..",
                        "org.chs.camlauncher.ui..",
                        "org.chs.camlauncher.language..")
                .because("CAMLVersion 负责版本与更新检查，只能被应用模块依赖，不能反向依赖");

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
    void versionModuleOnlyUsesJdkAndGson() {
        ArchRule rule = com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes()
                .that().resideInAPackage("org.chs.camlauncher.version..")
                .should().onlyDependOnClassesThat().resideInAnyPackage(
                        "java..", "javax..", "org.chs.camlauncher.version..",
                        "com.google.gson..", "org.apache.logging.log4j..")
                .because("CAMLVersion 的版本与更新服务只允许额外依赖 Gson 与 Log4j API");

        rule.check(classes);
    }
}
