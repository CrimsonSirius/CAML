plugins {
    // java-library 用来把 CAMLLanguage 暴露成 api 依赖：BackendSettings 的公开签名
    // 直接返回 LanguageSelectionMode / LanguageFallbackMode / LanguageService，
    // 用 implementation 会让消费者拿不到这些类型（现在只是靠 CAMLFront 自己也声明了一遍）。
    `java-library`
    id("caml.build-properties")
}

val optifineBridge = sourceSets.create("optifineBridge")

tasks.named<JavaCompile>(optifineBridge.compileJavaTaskName) {
    options.release.set(17)
}

tasks.processResources {
    dependsOn(optifineBridge.classesTaskName)
    from(optifineBridge.output) {
        into("optifine-bridge")
    }
}

dependencies {
    // CAMLLanguage 的类型出现在公开 API 签名里（BackendSettings 的 language* 方法），
    // 必须是 api 依赖，否则消费者拿不到其中的枚举与 LanguageTextProvider。
    api(project(":CAMLLanguage"))
    // 版本号同样出现在公开签名里（BackendStatus.version、启动占位符、User-Agent），
    // 用 api 让 CAMLFront 与打包脚本无需重复声明。
    api(project(":CAMLVersion"))
    implementation(libs.gson)
    implementation(libs.log4j.api)
    implementation(libs.twelvemonkeys.imageio.webp)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.register<JavaExec>("realClientSmoke") {
    group = "verification"
    description = "Launch real Minecraft clients for the manual loader smoke matrix."
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("org.chs.camlauncher.backend.smoke.RealClientSmokeMain")
    workingDir = rootProject.projectDir
    maxHeapSize = "1g"
    jvmArgs("-Djava.net.preferIPv4Stack=true")
    systemProperty("caml.download.httpVersion", "HTTP_1_1")
    environment("JAVA_TOOL_OPTIONS", "-Djava.net.preferIPv4Stack=true")
}
