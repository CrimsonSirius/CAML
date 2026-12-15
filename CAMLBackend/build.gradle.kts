plugins {
    // java-library 用来把 CAMLVersion 暴露成 api 依赖：BackendStatus 等公开签名
    // 直接使用其中的类型。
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
    // 版本号同样出现在公开签名里（BackendStatus.version、启动占位符、User-Agent），
    // 用 api 让 CAMLFront 与打包脚本无需重复声明。
    api(project(":CAMLVersion"))
    implementation(libs.gson)
    implementation(libs.log4j.api)
    implementation(libs.twelvemonkeys.imageio.webp)

    testImplementation(libs.junit.jupiter)
    testImplementation(project(":CAMLLanguage"))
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
