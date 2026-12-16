package org.chs.camlauncher.gradle

import org.gradle.api.GradleException
import java.io.File

/**
 * 打包 JDK 的定位与校验。
 *
 * <p>打包只接受 Zulu 25：既要自带 jpackage，也要满足供应商与版本要求，否则会把不可再分发的
 * JDK 打进安装包，`packaging/licenses` 里的许可文本也会与实际运行时不一致。</p>
 *
 * <p>此前这些函数散在 `caml.packaging.gradle.kts` 顶层，靠 `extra` 转交给平台脚本；
 * 现在由 [CamlPackagingExtension] 统一调用。</p>
 */
object JdkLocator {
    /** 读取 JDK 的 `release` 文件，返回 `(IMPLEMENTOR, JAVA_VERSION)`。 */
    fun readRelease(home: File): Pair<String, String>? {
        val release = File(home, "release")
        if (!release.isFile) return null
        val text = release.readText()
        val implementor = Regex("IMPLEMENTOR=\"([^\"]*)\"")
            .find(text)?.groupValues?.get(1).orEmpty()
        val version = Regex("JAVA_VERSION=\"([^\"]*)\"")
            .find(text)?.groupValues?.get(1).orEmpty()
        return implementor to version
    }

    /** 供日志与错误提示使用的 JDK 描述。 */
    fun describe(home: File): String {
        val release = readRelease(home) ?: return "无 release 文件"
        return "IMPLEMENTOR=\"${release.first}\", JAVA_VERSION=\"${release.second}\""
    }

    /** 是否满足打包要求：带 jpackage，且是 Azul 的 25。 */
    fun isPackageJdk(home: File, forWindows: Boolean): Boolean {
        val jpackage = if (forWindows) File(home, "bin/jpackage.exe") else File(home, "bin/jpackage")
        if (!jpackage.isFile) return false
        val release = readRelease(home) ?: return false
        return release.first.contains("Azul", ignoreCase = true) && release.second.startsWith("25")
    }

    /** 在候选根目录下按最多两层查找 JDK（形如 `<root>/<vendor>/<jdk>` 或 `<root>/<jdk>`）。 */
    fun candidatesUnder(root: File): List<File> {
        if (!root.isDirectory) return emptyList()
        val result = mutableListOf<File>()
        root.listFiles().orEmpty().sortedBy { it.name }.forEach { child ->
            if (!child.isDirectory) return@forEach
            result += child
            child.listFiles().orEmpty().sortedBy { it.name }.forEach { grandChild ->
                if (grandChild.isDirectory) result += grandChild
            }
        }
        return result
    }

    /** 常见 JDK 安装位置；用于在 IDE 里直接点任务、拿不到 `-PcamlJdkHome` 时自动兜底。 */
    fun searchRoots(forWindows: Boolean): List<File> {
        val roots = mutableListOf<File>()
        System.getenv("ZULU_HOME")?.trim()?.takeIf { it.isNotEmpty() }?.let { roots += File(it) }
        val userHome = File(System.getProperty("user.home"))
        roots += File(userHome, ".jdks")
        roots += File(userHome, ".sdkman/candidates/java")
        roots += File(userHome, ".gradle/jdks")
        if (forWindows) {
            listOf("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA").forEach { name ->
                System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() }?.let { base ->
                    listOf("Zulu", "Azul", "Programs/Zulu", "Eclipse Adoptium", "Microsoft")
                        .forEach { roots += File(base, it) }
                }
            }
        } else {
            roots += File("/usr/lib/jvm")
            roots += File("/usr/lib64/jvm")
            roots += File("/opt")
        }
        return roots
    }

    /** 扫描常见安装位置，返回所有合格的 Zulu 25。 */
    fun discover(forWindows: Boolean): List<File> = searchRoots(forWindows)
        .flatMap(::candidatesUnder)
        .distinctBy { it.absolutePath }
        .filter { isPackageJdk(it, forWindows) }

    /**
     * 隐式候选：显式没有配置 `camlJdkHome` 时依次尝试。
     *
     * <p>在 IDE 里直接点打包任务时无法附加 `-PcamlJdkHome`，且 Gradle daemon 的 `JAVA_HOME`
     * 往往是 IDE 自身的 JDK（可能不是 Zulu 25），因此把 PATH 上的 jpackage、`JAVA_HOME`、
     * Gradle 工具链和常见安装目录都当作候选，逐个用 [isPackageJdk] 校验。</p>
     */
    fun implicitCandidates(forWindows: Boolean, fallbackJdk: File?): List<Pair<File, String>> {
        val candidates = mutableListOf<Pair<File, String>>()

        PackagingSupport.findExecutable(if (forWindows) "jpackage.exe" else "jpackage")
            ?.let { jpackage ->
                jpackage.parentFile?.parentFile?.let { candidates += it to "PATH 中的 jpackage" }
            }
        System.getenv("JAVA_HOME")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            candidates += File(it) to "JAVA_HOME"
        }
        fallbackJdk?.let { candidates += it to "Gradle 工具链" }
        discover(forWindows).forEach { candidates += it to "自动发现" }

        return candidates.distinctBy { it.first.absolutePath }
    }

    /**
     * 解析打包用的 JDK。
     *
     * <p>显式 `-PcamlJdkHome` 必须可靠：指向非 Zulu 25 的 JDK 时直接失败。没有显式配置时
     * 按 [implicitCandidates] 的顺序挑第一个合格的，因此在 IDE 里直接点任务、`JAVA_HOME`
     * 指向别的 JDK 也能找到本机 Zulu 25。</p>
     *
     * @param log 发现候选时的记录回调；传 `null` 表示静默（ValueSource 里没有 logger）
     */
    fun resolve(
        configuredHome: String?,
        forWindows: Boolean,
        fallbackJdk: File?,
        log: ((String) -> Unit)?,
    ): File {
        val platformLabel = if (forWindows) "Windows" else "Linux"
        val expectedJdk = "Zulu JDK 25（Azul Systems）"
        val configured = configuredHome?.trim()?.takeIf { it.isNotEmpty() }

        if (configured != null) {
            val home = File(configured)
            if (isPackageJdk(home, forWindows)) return home
            throw GradleException(
                "$platformLabel 发布包必须使用 $expectedJdk 构建，" +
                    "避免把不可再分发的 JDK 打进安装包，并保证 packaging/licenses 中的许可文本" +
                    "与实际运行时一致。camlJdkHome 当前指向：${home.absolutePath}" +
                    "（${describe(home)}）。请改用 \"-PcamlJdkHome=<Zulu 25 路径>\"，" +
                    "或在 ~/.gradle/gradle.properties 中设置 camlJdkHome。"
            )
        }

        val rejected = mutableListOf<String>()
        for ((home, origin) in implicitCandidates(forWindows, fallbackJdk)) {
            if (isPackageJdk(home, forWindows)) {
                log?.invoke("打包使用 $origin 的 JDK：${home.absolutePath}")
                return home
            }
            if (home.isDirectory) {
                rejected += "  - $origin: ${home.absolutePath}（${describe(home)}）"
            }
        }

        throw GradleException(
            buildString {
                appendLine("$platformLabel 发布包必须使用 $expectedJdk 构建，但没有找到可用的 JDK。")
                if (rejected.isNotEmpty()) {
                    appendLine("已检查：")
                    rejected.forEach { appendLine(it) }
                }
                appendLine("解决办法（任选一种）：")
                appendLine("  - 命令行：\"-PcamlJdkHome=<Zulu 25 路径>\"")
                appendLine("  - IDE 里点任务：在 ~/.gradle/gradle.properties 写入 camlJdkHome=<Zulu 25 路径>")
                appendLine("  - 或设置环境变量 JAVA_HOME / ZULU_HOME 指向 Zulu 25")
            }.trimEnd()
        )
    }
}
