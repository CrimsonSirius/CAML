import org.chs.camlauncher.gradle.CamlPackagingExtension
import org.chs.camlauncher.gradle.GenerateVersionPropertiesTask
import org.chs.camlauncher.gradle.PackagingLayout
import org.chs.camlauncher.gradle.PackagingSupport
import org.gradle.api.plugins.JavaApplication
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService

/**
 * 打包编排入口。
 *
 * <p>本脚本只负责三件事：给 [CamlPackagingExtension] 设定默认值、把被分发应用的启动信息接进来、
 * 应用平台插件。目录布局在 [PackagingLayout]、JDK 定位在
 * [org.chs.camlauncher.gradle.JdkLocator]、校验与文件操作在
 * [org.chs.camlauncher.gradle.PackagingSupport]、具体动作在 `org.chs.camlauncher.gradle`
 * 的任务类——此前这些都堆在本文件里（约 570 行）。</p>
 */

// 少列一个模块时，安装包只会在用户点开时抛 ClassNotFoundException，
// 因此 smokeTestPackagedApp 会校验裁剪运行时的 release 文件是否覆盖这里。
val defaultRuntimeModules = "java.base,java.desktop,java.logging,java.management,java.naming," +
    "java.net.http,java.prefs,java.scripting,java.sql,java.xml," +
    "jdk.management,jdk.unsupported,jdk.jfr"

val packaging = extensions.create<CamlPackagingExtension>("camlPackaging")

packaging.appName.convention("CAML")
packaging.appProjectPath.convention(":CAMLFront")
packaging.version.convention(providers.gradleProperty("camlVersion").orElse("dev"))
packaging.release.convention(providers.gradleProperty("camlRelease").orElse("1"))
packaging.jdkHome.convention(providers.gradleProperty("camlJdkHome").orElse(""))
packaging.runtimeModules.convention(defaultRuntimeModules)

/**
 * 固定的升级 UUID：jpackage 用它识别「同一产品的不同版本」，
 * 一旦发布就不能再改，否则新版本会与旧版本并存而不是升级。
 */
packaging.windowsUpgradeUuid.convention("6f1c2b4a-8f2d-4e57-9d3a-1b7c5e9a2f60")

packaging.packagingDirectory.convention(rootProject.layout.projectDirectory.dir("packaging"))
packaging.packagesDirectory.convention(rootProject.layout.buildDirectory.dir("packages"))

// 待分发的 jar、mainClass、installDist 布局只有 app 项目知道。这是本插件唯一读取
// 其它项目模型的地方，显式声明求值顺序，避免依赖 settings 里 include 的先后。
val appPath = packaging.appProjectPath.get()
evaluationDependsOn(appPath)
val appProject = project(appPath)
packaging.mainClass.set(appProject.extensions.getByType(JavaApplication::class.java).mainClass)
packaging.mainJarName.set("${appProject.name}-${appProject.version}.jar")
packaging.appInstallLibDirectory.set(
    appProject.layout.buildDirectory.dir("install/${appProject.name}/lib")
)

// 工具链里的 JDK 只是隐式候选之一，取不到不算错误，因此用 runCatching 兜住。
val javaToolchains = extensions.getByType(JavaToolchainService::class.java)
packaging.fallbackJdkDirectory.convention(
    providers.provider {
        runCatching {
            javaToolchains.launcherFor {
                languageVersion.set(JavaLanguageVersion.of(25))
            }.get()
        }.getOrNull()?.metadata?.installationPath?.asFile
    }
)

val layout = PackagingLayout(
    packagingDirectory = packaging.packagingDirectory.get().asFile,
    packagesDirectory = packaging.packagesDirectory.get().asFile,
    licenseFile = rootProject.file("LICENSE"),
    appName = packaging.appName.get(),
    version = packaging.version.get(),
    release = packaging.release.get(),
)
extensions.add(PackagingLayout::class.java, "camlPackagingLayout", layout)

// 构建期版本资源随运行时所在的后端模块发布，并与打包版本保持同源。
rootProject.findProject(":CAMLBackend")?.tasks
    ?.withType(GenerateVersionPropertiesTask::class.java)
    ?.configureEach {
        version.set(packaging.version)
}

/*
 * ---- 兼容桥：供尚未迁移的 Linux 打包脚本使用 ----
 *
 * `caml.packaging.linux.gradle.kts` 目前仍由 Linux 负责人按旧约定维护（读取 extra 中的
 * 路径与辅助函数）。这里只做「把类型化上下文映射成旧键」的转换，不承载任何平台逻辑；
 * Linux 脚本迁移到 camlPackaging 扩展后，整块可以删除。
 */
extra["camlPackageVersion"] = packaging.version
extra["camlPackageRelease"] = packaging.release
extra["camlPackagingDirectory"] = layout.packagingDirectory
extra["camlPackagedRuntimeModules"] = packaging.runtimeModules.get()
extra["camlFrontMainJarName"] = packaging.mainJarName.get()
extra["camlFrontMainClass"] = packaging.mainClass.get()
extra["camlFrontInstallLibDirectory"] = packaging.appInstallLibDirectory.get().asFile

extra["camlLinuxPackageDirectory"] = layout.linux.packageDirectory
extra["camlLinuxInputDirectory"] = layout.linux.inputDirectory
extra["camlLinuxAppImageParent"] = layout.linux.appImageParent
extra["camlLinuxAppImage"] = layout.linux.appImage
extra["camlLinuxRoot"] = layout.linux.rootDirectory
extra["camlDebRoot"] = layout.linux.debRoot
extra["camlLinuxZuluNoticesDirectory"] = layout.linux.zuluNoticesDirectory
extra["camlDebOutput"] = layout.linux.debOutput
extra["camlRpmTopDirectory"] = layout.linux.rpmTopDirectory
extra["camlRpmOutput"] = layout.linux.rpmOutput

extra["camlResolvePackageJdkHome"] = { forWindows: Boolean ->
    packaging.resolveJdk(forWindows) { message -> project.logger.lifecycle(message) }
}
extra["camlValidatePackageVersion"] = { version: String ->
    PackagingSupport.validatePackageVersion(version)
}
extra["camlValidateLinuxArchitecture"] = { PackagingSupport.validateLinuxArchitecture() }

pluginManager.apply("caml.packaging.linux")
pluginManager.apply("caml.packaging.windows")
pluginManager.apply("caml.packaging.reporting")
pluginManager.apply("caml.packaging.smoke")
