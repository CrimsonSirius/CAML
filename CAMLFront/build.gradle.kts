plugins {
    java
    application
    id("org.openjfx.javafxplugin") version "0.1.0"
}

dependencies {
    implementation(project(":CAMLBackend"))
    implementation(project(":CAMLUI"))
    implementation(libs.log4j.api)
    runtimeOnly(libs.log4j.core)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    // 架构约束的可执行版本：见 CAMLFront 的 ArchitectureBoundaryTest。
    testImplementation(libs.archunit.junit5)
    // 仅用于扫描 CAMLLanguage 生成器字节码是否符合模块边界，不进入运行时依赖。
    testImplementation(project(":CAMLLanguage"))
}

javafx {
    version = libs.versions.javafx.get()
    modules("javafx.controls", "javafx.fxml")
}

application {
    mainClass.set("org.chs.camlauncher.front.CAMLApplication")
    applicationDefaultJvmArgs = listOf(
        "-Djavafx.enablePreview=true",
        "-Djavafx.suppressPreviewWarning=true"
    )
}
