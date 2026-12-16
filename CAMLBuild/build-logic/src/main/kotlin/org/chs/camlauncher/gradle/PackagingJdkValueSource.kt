package org.chs.camlauncher.gradle

import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import java.io.File

/**
 * 延迟解析打包 JDK。
 *
 * <p>放到 ValueSource 而不是在配置阶段直接调用：解析失败（本机没有 Zulu 25、
 * `-PcamlJdkHome` 指错）只在真正打包时报告，`./gradlew test` 之类的任务不再被本机
 * 环境挡住。用 ValueSource 而不是 `providers.provider {}` 是因为后者的闭包会被
 * 配置缓存序列化，而这里只需要三个可序列化的参数。</p>
 */
abstract class PackagingJdkValueSource : ValueSource<File, PackagingJdkValueSource.Params> {
    interface Params : ValueSourceParameters {
        val configuredHome: Property<String>
        val fallbackHome: Property<String>
        val forWindows: Property<Boolean>

        /**
         * 允许解析失败时返回 {@code null}。
         *
         * <p>冒烟校验只需要「能编译能运行的 JDK」，本机没有 Zulu 25 时不该连带失败；
         * 真正打包（jpackage）则必须严格要求。</p>
         */
        val optional: Property<Boolean>
    }

    override fun obtain(): File? = runCatching {
        JdkLocator.resolve(
            configuredHome = parameters.configuredHome.orNull,
            forWindows = parameters.forWindows.getOrElse(false),
            fallbackJdk = parameters.fallbackHome.orNull
                ?.takeIf { it.isNotBlank() }
                ?.let(::File),
            log = null,
        )
    }.getOrElse { error ->
        if (parameters.optional.getOrElse(false)) null else throw error
    }
}
