import org.chs.camlauncher.gradle.PackagingSupport
import org.chs.camlauncher.gradle.SmokeTestTask
import org.gradle.api.provider.Provider

import java.io.File

@Suppress("UNCHECKED_CAST")
private fun <T> caml(key: String): T = extra[key] as T

private val packageVersion = caml<Provider<String>>("camlPackageVersion")
private val packagingDirectory = caml<File>("camlPackagingDirectory")
private val windowsAppImage = caml<File>("camlWindowsAppImage")
private val linuxAppImage = caml<File>("camlLinuxAppImage")
private val packagedRuntimeModules = caml<String>("camlPackagedRuntimeModules")
private val resolvePackageJdkHome = caml<(Boolean) -> File>("camlResolvePackageJdkHome")

val smokeTestPackagedApp = project.tasks.register<SmokeTestTask>("smokeTestPackagedApp") {
    group = "caml"
    description = "用 app-image 自身的启动参数启动后端，校验模块布局与裁剪运行时。"
    appImage.set(if (PackagingSupport.isWindowsHost()) windowsAppImage else linuxAppImage)
    expectedVersion.set(packageVersion)
    runtimeModules.set(packagedRuntimeModules)
    smokeSource.set(File(packagingDirectory, "smoke/BackendSmoke.java"))
    jdkHome.set(
        runCatching { resolvePackageJdkHome(PackagingSupport.isWindowsHost()) }
            .getOrElse { File(System.getProperty("java.home")) }
    )
    workingDirectory.set(project.rootProject.projectDir)
    smokeDirectory.set(project.rootProject.layout.buildDirectory.dir("smoke").get().asFile)
}
