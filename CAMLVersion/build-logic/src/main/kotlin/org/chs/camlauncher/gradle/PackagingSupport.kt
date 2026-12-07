package org.chs.camlauncher.gradle

import org.gradle.api.GradleException
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * 打包通用能力：主机判断、版本/架构校验、文件复制与摘要、ICO 编码。
 *
 * <p>这些函数此前在 `caml.packaging.gradle.kts` 里各有一份「脚本版」与「对象版」，
 * 由 `extra` 键分发给不同调用方，而真正被调用的只有对象版——脚本版成为死代码并开始漂移
 * （例如 `copyExecutable` 的权限位、`validatePackageVersion` 的提示文案）。
 * 现在只保留这一份实现。</p>
 */
object PackagingSupport {
    /** 在 `PATH` 上查找可执行文件，Windows 会补 `.exe`。 */
    fun findExecutable(name: String): File? {
        val path = System.getenv("PATH") ?: return null
        val names = if (isWindowsHost() && !name.endsWith(".exe", ignoreCase = true)) {
            listOf(name, "$name.exe")
        } else {
            listOf(name)
        }
        return path.split(File.pathSeparator)
            .asSequence()
            .flatMap { directory -> names.asSequence().map { File(directory, it) } }
            .firstOrNull { it.isFile && it.canExecute() }
    }

    fun isLinuxHost(): Boolean = System.getProperty("os.name").lowercase().contains("linux")

    fun isWindowsHost(): Boolean = System.getProperty("os.name").lowercase().contains("win")

    /**
     * 校验发布包版本号：必须是数字和点。
     *
     * <p>`dev` 也会在这里失败——它是未注入版本号时的占位值，不能进发布包。</p>
     */
    fun validatePackageVersion(version: String) {
        if (VERSION_PATTERN.matches(version)) return
        throw GradleException(
            buildString {
                appendLine("camlVersion 必须是数字和点组成的版本号，例如 1.2.3；当前值：$version")
                appendLine("发布包必须显式提供版本号，未传 -PcamlVersion 时按 dev 处理并在此失败。")
                appendLine("  PowerShell：.\\gradlew.bat packageWindows \"-PcamlVersion=1.2.3\"")
                appendLine("  Bash：      ./gradlew packageLinux \"-PcamlVersion=1.2.3\"")
                appendLine(
                    "PowerShell 5.1 会把不带引号的 -PcamlVersion=1.2.3 拆成 -PcamlVersion 和 .2.3，" +
                        "Gradle 因此报 Task '.2.3' not found，所以示例统一加引号。"
                )
                appendLine("Gradle 不读取 Git tag；tag 只在 CI 中被解析成 -PcamlVersion。")
            }.trimEnd()
        )
    }

    fun validateLinuxArchitecture() {
        val architecture = System.getProperty("os.arch").lowercase()
        if (architecture != "amd64" && architecture != "x86_64") {
            throw GradleException("当前 Linux 打包仅支持 x86_64/amd64；当前架构：$architecture")
        }
    }

    fun validateWindowsArchitecture() {
        val architecture = System.getProperty("os.arch").lowercase()
        if (architecture != "amd64" && architecture != "x86_64") {
            throw GradleException("当前 Windows 打包仅支持 x64/amd64；当前架构：$architecture")
        }
    }

    /** EXE/MSI 的 ProductVersion 只接受 major.minor.build，且每段 0-255。 */
    fun validateWindowsVersion(version: String) {
        val parts = version.split('.')
        val valid = parts.size in 1..3 && parts.all { part ->
            val number = part.toIntOrNull()
            number != null && number in 0..255
        }
        if (!valid) {
            throw GradleException(
                "Windows 安装包的版本号必须是 major.minor.build 形式（每段 0-255）；当前值：$version"
            )
        }
    }

    /** jpackage 生成 exe/msi 时依赖 WiX Toolset，提前给出可读的错误提示。 */
    fun requireWix() {
        if (findExecutable("wix") == null &&
            findExecutable("light") == null &&
            findExecutable("candle") == null
        ) {
            throw GradleException(
                "未找到 WiX Toolset。请安装 WiX 3.14 或 WiX 4.0.4+ 并把 bin 目录加入 PATH：" +
                    "https://wixtoolset.org/docs/download/ 。" +
                    " 只想要免安装包时改用 packageWindowsPortable（不需要 WiX）。"
            )
        }
    }

    /** 目录树的千字节大小，向上取整；`excluded` 子树不计入（deb 用来排除 `DEBIAN/`）。 */
    fun installedSizeKb(root: File, excluded: File? = null): Long {
        val excludedPath = excluded?.toPath()
        var bytes = 0L
        root.walkTopDown()
            .filter { it.isFile }
            .filter { file -> excludedPath == null || !file.toPath().startsWith(excludedPath) }
            .forEach { file -> bytes += file.length() }
        return (bytes + 1023) / 1024
    }

    /**
     * 复制可执行文件，并给所有用户加上执行位。
     *
     * <p>deb 的 `DEBIAN/postinst`、`postrm` 与 `usr/bin/caml` 都需要 0755；只给属主加执行位
     * 会让普通用户启动失败。</p>
     */
    fun copyExecutable(source: File, target: File) {
        target.parentFile.mkdirs()
        Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        target.setExecutable(true, false)
        target.setReadable(true, false)
    }

    /**
     * 删除文件或目录树，必要时先去掉只读属性。
     *
     * <p>jpackage 产出的文件带只读属性，Windows 上直接删除会抛 `AccessDeniedException`；
     * 目录树需要逐层恢复写权限，只改顶层目录不够。删除失败要显式报错——静默失败会让后续
     * 任务读到上一次的旧产物。</p>
     */
    fun deleteReadOnly(file: File) {
        if (!file.exists()) return
        if (file.isDirectory) {
            file.walkBottomUp().forEach { it.setWritable(true) }
        } else {
            file.setWritable(true)
        }
        val deleted = if (file.isDirectory) file.deleteRecursively() else file.delete()
        if (!deleted && file.exists()) {
            throw GradleException("无法删除旧产物：${file.absolutePath}")
        }
    }

    /** 递归复制目录树，保留属性与执行位。 */
    fun copyTree(source: File, target: File) {
        source.walkTopDown().forEach { file ->
            val destination = File(target, file.relativeTo(source).invariantSeparatorsPath)
            if (file.isDirectory) {
                destination.mkdirs()
            } else {
                destination.parentFile.mkdirs()
                Files.copy(
                    file.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.COPY_ATTRIBUTES
                )
                if (file.canExecute()) {
                    destination.setExecutable(true, false)
                }
            }
        }
    }

    /** 计算文件摘要，`algorithm` 取 `MD5` / `SHA-256`。 */
    fun digest(file: File, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** 生成 deb 的 `md5sums`，跳过 `DEBIAN/` 自身。 */
    fun writeMd5sums(root: File, debianDirectory: File) {
        val lines = root.walkTopDown()
            .filter { it.isFile && !it.startsWith(debianDirectory) }
            .map { file ->
                "${digest(file, "MD5")}  ${file.relativeTo(root).invariantSeparatorsPath}"
            }
            .sorted()
            .toList()
        File(debianDirectory, "md5sums").writeText(lines.joinToString("\n") + "\n")
    }

    /** 把诊断文本写进 GitHub Actions 的 Run Summary（本地运行时静默跳过）。 */
    fun appendStepSummary(text: String) {
        val target = System.getenv("GITHUB_STEP_SUMMARY")?.trim().orEmpty()
        if (target.isEmpty()) return
        runCatching { File(target).appendText(text + System.lineSeparator()) }
    }

    /** 由一张位图生成多尺寸 ICO（Windows 安装包图标）。 */
    fun writeIco(target: File, source: BufferedImage, sizes: List<Int>) {
        val images = sizes.map { icoImageData(scaleIcon(source, it)) }
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)

        data.write(byteArrayOf(0, 0, 1, 0))          // reserved, type = icon
        data.write(byteArrayOf(sizes.size.toByte(), 0))

        var offset = 6 + 16 * sizes.size
        sizes.forEachIndexed { index, size ->
            val dimension = if (size >= 256) 0 else size
            data.write(dimension)
            data.write(dimension)
            data.write(0)                            // 调色板颜色数
            data.write(0)                            // 保留
            data.write(byteArrayOf(1, 0))            // planes
            data.write(byteArrayOf(32, 0))           // 每像素位数
            data.write(littleEndian(images[index].size))
            data.write(littleEndian(offset))
            offset += images[index].size
        }
        images.forEach { data.write(it) }

        data.flush()
        target.parentFile.mkdirs()
        target.writeBytes(out.toByteArray())
    }

    private fun scaleIcon(source: BufferedImage, size: Int): BufferedImage {
        val target = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val graphics = target.createGraphics()
        try {
            graphics.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BICUBIC
            )
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            graphics.drawImage(source, 0, 0, size, size, null)
        } finally {
            graphics.dispose()
        }
        return target
    }

    private fun littleEndian(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte()
    )

    /** 把一张 ARGB 位图编码成 ICO 中的 32bpp DIB 数据（含 AND 掩码）。 */
    private fun icoImageData(image: BufferedImage): ByteArray {
        val width = image.width
        val height = image.height
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)

        data.write(littleEndian(40))                 // BITMAPINFOHEADER 大小
        data.write(littleEndian(width))
        data.write(littleEndian(height * 2))         // 高度包含 AND 掩码
        data.write(byteArrayOf(1, 0))                // planes
        data.write(byteArrayOf(32, 0))               // 每像素位数
        data.write(littleEndian(0))                  // BI_RGB
        data.write(littleEndian(width * height * 4))
        repeat(4) { data.write(littleEndian(0)) }    // 分辨率与调色板信息

        for (y in height - 1 downTo 0) {
            for (x in 0 until width) {
                val argb = image.getRGB(x, y)
                data.write(argb and 0xFF)            // B
                data.write((argb shr 8) and 0xFF)    // G
                data.write((argb shr 16) and 0xFF)   // R
                data.write((argb ushr 24) and 0xFF)  // A
            }
        }

        // AND 掩码全 0（透明度由 alpha 通道表达），每行按 4 字节对齐。
        val maskRow = ByteArray(((width + 31) / 32) * 4)
        repeat(height) { data.write(maskRow) }

        data.flush()
        return out.toByteArray()
    }

    private val VERSION_PATTERN = Regex("[0-9]+(\\.[0-9]+)*")
}


