package org.chs.camlauncher.gradle

import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ProviderFactory
import java.io.File
import javax.inject.Inject

/**
 * `caml.packaging` 的唯一配置入口。
 *
 * <p>此前五个脚本靠 `extra["camlXxx"]` 传值、传函数：键名写错不会编译失败，取用时还要
 * `as T` 强转，同一份实现还会各留一份（脚本里一份、[PackagingSupport] 一份）逐渐漂移。
 * 现在打包上下文收进 Gradle 扩展，平台脚本用 `extensions.getByType` 取用，版本、
 * 目录、JDK 与运行时模块各只有一份定义。</p>
 *
 * <p>默认值都在 `caml.packaging` 里用 convention 设定；`CAMLVersion/build.gradle.kts`
 * 只在需要改变「被分发的应用」时覆盖。</p>
 */
abstract class CamlPackagingExtension @Inject constructor(private val providers: ProviderFactory) {
    /** jpackage 的 `--name`，同时决定 app-image 的目录名。 */
    abstract val appName: Property<String>

    /** 待分发应用所在的项目路径；打包任务靠它拿 `mainClass` 和 `installDist` 布局。 */
    abstract val appProjectPath: Property<String>

    /** 发布版本号，对应 `-PcamlVersion`；缺省 `dev`，打包任务会拒绝它。 */
    abstract val version: Property<String>

    /** 包修订号，对应 `-PcamlRelease`。 */
    abstract val release: Property<String>

    /** 显式指定的打包 JDK，对应 `-PcamlJdkHome`；空白表示走隐式候选。 */
    abstract val jdkHome: Property<String>

    /** 打进裁剪运行时的模块集，Linux 与 Windows 共用。 */
    abstract val runtimeModules: Property<String>

    /** Windows 升级 UUID：identifies 同一产品的不同版本，发布后不可修改。 */
    abstract val windowsUpgradeUuid: Property<String>

    /** 打包素材目录，即仓库里的 `packaging/`。 */
    abstract val packagingDirectory: DirectoryProperty

    /** 产物目录，即根项目的 `build/packages/`。 */
    abstract val packagesDirectory: DirectoryProperty

    /** 由 app 项目的 `application` 扩展解析后写入的主类。 */
    abstract val mainClass: Property<String>

    /** app 项目 `installDist` 生成的启动 jar 名。 */
    abstract val mainJarName: Property<String>

    /** app 项目 `installDist` 的 lib 目录。 */
    abstract val appInstallLibDirectory: DirectoryProperty

    /** Gradle 工具链解析到的 JDK，作为隐式候选之一。 */
    abstract val fallbackJdkDirectory: Property<File>

    /**
     * app 项目里需要先执行的任务路径，例如 `:CAMLFront:installDist`。
     *
     * <p>打包任务注册在本模块，产物却来自 app 项目；把拼接规则放这里，
     * 平台脚本里不再出现 `":CAMLFront:..."` 这类字面量。</p>
     */
    fun appTask(name: String): String = "${appProjectPath.get()}:$name"

    /**
     * 打包 JDK 的延迟解析。
     *
     * <p>只在任务真正读取 `jdkHome` 时查找并校验，因此 `./gradlew test` 之类的任务
     * 不再因为本机没有 Zulu 25 而在配置阶段失败。</p>
     *
     * @param optional 解析失败时返回「无值」而不是报错；冒烟校验用它回退到系统 JDK
     */
    fun jdkHomeProvider(forWindows: Boolean, optional: Boolean = false): Provider<File> =
        providers.of(PackagingJdkValueSource::class.java) {
            parameters.configuredHome.set(jdkHome)
            parameters.fallbackHome.set(
                fallbackJdkDirectory.map { directory -> directory.absolutePath }
            )
            parameters.forWindows.set(forWindows)
            parameters.optional.set(optional)
        }

    /** 立即解析打包 JDK；用于需要当场展示候选清单或提示错误的地方。 */
    fun resolveJdk(forWindows: Boolean, log: (String) -> Unit = {}): File =
        JdkLocator.resolve(
            configuredHome = jdkHome.orNull,
            forWindows = forWindows,
            fallbackJdk = fallbackJdkDirectory.orNull,
            log = log,
        )

    /** 隐式候选清单：`(JDK 根目录, 来源说明)`。 */
    fun implicitJdkCandidates(forWindows: Boolean): List<Pair<File, String>> =
        JdkLocator.implicitCandidates(forWindows, fallbackJdkDirectory.orNull)
}
