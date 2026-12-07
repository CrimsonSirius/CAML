import org.chs.camlauncher.gradle.CamlPackagingExtension
import org.chs.camlauncher.gradle.PackagingLayout
import org.chs.camlauncher.gradle.PackagingSupport
import org.chs.camlauncher.gradle.SmokeTestTask
import java.io.File

val packaging = extensions.getByType(CamlPackagingExtension::class.java)
val layout = extensions.getByType(PackagingLayout::class.java)

val smokeTestPackagedApp = tasks.register<SmokeTestTask>("smokeTestPackagedApp") {
    group = "caml"
    description = "用 app-image 自身的启动参数启动后端，校验模块布局与裁剪运行时。"
    val forWindows = PackagingSupport.isWindowsHost()
    // Windows app-image 由本模块的打包任务产出，显式声明依赖，避免同一构建里先打包再冒烟时
    // Gradle 报「读取了其他任务的输出」。Linux 侧任务图由 Linux 负责人维护，这里不隐式触发。
    if (forWindows) {
        dependsOn("packageWindowsAppImage")
    }

    appImage.set(if (forWindows) layout.windows.appImage else layout.linux.appImage)
    expectedVersion.set(packaging.version)
    runtimeModules.set(packaging.runtimeModules)
    smokeSource.set(layout.smokeSource)
    // 冒烟只需要能编译和运行，本机 JDK 即可；打包 JDK 解析失败时也不要连带失败。
    jdkHome.set(
        packaging.jdkHomeProvider(forWindows, optional = true)
            .orElse(File(System.getProperty("java.home")))
    )
    workingDirectory.set(rootProject.projectDir)
    smokeDirectory.set(rootProject.layout.buildDirectory.dir("smoke").get().asFile)
}