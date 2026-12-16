import org.chs.camlauncher.gradle.CamlPackagingExtension
import org.chs.camlauncher.gradle.CollectPackagesTask
import org.chs.camlauncher.gradle.JdkLocator
import org.chs.camlauncher.gradle.PackagingLayout
import org.chs.camlauncher.gradle.PackagingSupport
import org.chs.camlauncher.gradle.PrintPackagingJdkTask
import org.gradle.api.GradleException
import java.io.File

val packaging = extensions.getByType(CamlPackagingExtension::class.java)
val layout = extensions.getByType(PackagingLayout::class.java)

val collectPackages = tasks.register<CollectPackagesTask>("collectPackages") {
    group = "caml"
    description = "生成当前平台发布包，并在 build/packages 生成统一的 SHA256SUMS.txt。"
    dependsOn("packageLinux", "packageWindowsPortable")
    linuxDirectory.set(layout.linux.packageDirectory)
    windowsDirectory.set(layout.windows.packageDirectory)
    outputFile.set(File(layout.packagesDirectory, "SHA256SUMS.txt"))
}

val printPackagingJdk = tasks.register<PrintPackagingJdkTask>("printPackagingJdk") {
    group = "caml"
    description = "打印打包会使用的 JDK 和候选清单，用于排查供应商/版本不匹配。"
    lines.set(providers.provider {
        buildList {
            val forWindows = PackagingSupport.isWindowsHost()
            add("平台：${System.getProperty("os.name")}（${System.getProperty("os.arch")}）")
            val configured = packaging.jdkHome.orNull?.takeIf { it.isNotBlank() } ?: "（未设置）"
            add("显式配置 camlJdkHome：$configured")
            add("候选清单：")
            packaging.implicitJdkCandidates(forWindows).forEach { (home, origin) ->
                val status = if (JdkLocator.isPackageJdk(home, forWindows)) "可用" else "跳过"
                add("  [$status] $origin -> ${home.absolutePath}（${JdkLocator.describe(home)}）")
            }
            try {
                add("打包将使用：${packaging.resolveJdk(forWindows) { logger.lifecycle(it) }.absolutePath}")
            } catch (exception: GradleException) {
                add(exception.message.orEmpty())
            }
        }
    })
}

