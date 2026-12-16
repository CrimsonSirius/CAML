plugins {
    `java-library`
}

dependencies {
    implementation(libs.gson)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// Generates the lang JSON files into CAMLBackend resources from LanguageTranslationGenerator subclasses.
// Run with: gradlew :CAMLLanguage:generateTranslation
tasks.register<JavaExec>("generateTranslation") {
    group = "caml"
    description = "Generate language JSON files from LanguageTranslationGenerator subclasses."
    dependsOn(tasks.named("classes"))
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.chs.camlauncher.language.generator.TranslationGeneratorRunner")
    args(rootProject.layout.projectDirectory
            .dir("CAMLBackend/src/main/resources/lang").asFile.absolutePath)
}

tasks.test {
    // 生成器测试直接比对 Backend 的运行时资源目录，不引入模块间项目依赖。
    systemProperty(
        "caml.runtimeLanguageResources",
        rootProject.layout.projectDirectory
            .dir("CAMLBackend/src/main/resources/lang").asFile.absolutePath
    )
}
