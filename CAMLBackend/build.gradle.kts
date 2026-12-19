plugins {
    // 纯 Java 后端库；版本号、版本比较与更新检查都在本模块内。
    `java-library`
    // 构建期版本资源：GenerateVersionPropertiesTask 写入 caml-version.properties
    id("caml.version")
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
    implementation(libs.gson)
    implementation(libs.log4j.api)
    implementation(libs.twelvemonkeys.imageio.webp)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.log4j.core)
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
