import org.chs.camlauncher.gradle.CollectPackagesTask
import org.chs.camlauncher.gradle.PrintPackagingJdkTask
import org.gradle.api.provider.Provider

import java.io.File

@Suppress("UNCHECKED_CAST")
private fun <T> caml(key: String): T = extra[key] as T

private val packagesDirectory = caml<File>("camlPackagesDirectory")
private val linuxPackageDirectory = caml<File>("camlLinuxPackageDirectory")
private val windowsPackageDirectory = caml<File>("camlWindowsPackageDirectory")
private val packageJdkHome = caml<Provider<String>>("camlPackageJdkHome")
private val isWindowsHost = caml<() -> Boolean>("camlIsWindowsHost")
private val implicitPackageJdkCandidates =
    caml<(Boolean) -> List<Pair<File, String>>>("camlImplicitPackageJdkCandidates")
private val isPackageJdk = caml<(File, Boolean) -> Boolean>("camlIsPackageJdk")
private val describeJdk = caml<(File) -> String>("camlDescribeJdk")
private val resolvePackageJdkHome = caml<(Boolean) -> File>("camlResolvePackageJdkHome")

val collectPackages = project.tasks.register<CollectPackagesTask>("collectPackages") {
    group = "caml"
    description = "生成当前平台发布包，并在 build/packages 生成统一的 SHA256SUMS.txt。"
    dependsOn("packageLinux", "packageWindowsPortable")
    linuxDirectory.set(linuxPackageDirectory)
    windowsDirectory.set(windowsPackageDirectory)
    outputFile.set(File(packagesDirectory, "SHA256SUMS.txt"))
}

val printPackagingJdk = project.tasks.register<PrintPackagingJdkTask>("printPackagingJdk") {
    group = "caml"
    description = "打印打包会使用的 JDK 和候选清单，用于排查供应商/版本不匹配。"
    lines.set(providers.provider {
        buildList {
            val forWindows = isWindowsHost()
            add("平台：${System.getProperty("os.name")}（${System.getProperty("os.arch")}）")
            add("显式配置 camlJdkHome：${packageJdkHome.orNull ?: "（未设置）"}")
            add("候选清单：")
            implicitPackageJdkCandidates(forWindows).forEach { (home, origin) ->
                val status = if (isPackageJdk(home, forWindows)) "可用" else "跳过"
                add("  [$status] $origin -> ${home.absolutePath}（${describeJdk(home)}）")
            }
            try {
                add("打包将使用：${resolvePackageJdkHome(forWindows).absolutePath}")
            } catch (exception: GradleException) {
                add(exception.message.orEmpty())
            }
        }
    })
}
