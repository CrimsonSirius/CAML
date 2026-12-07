import org.gradle.api.plugins.JavaApplication
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.imageio.ImageIO

project.evaluationDependsOn(":CAMLFront")

val frontProject = project(":CAMLFront")
val frontApplication = frontProject.extensions.getByType(JavaApplication::class.java)
val frontMainClass = frontApplication.mainClass.get()
val frontMainJarName = "CAMLFront-${frontProject.version}.jar"
val frontInstallLibDirectory = frontProject.layout.buildDirectory
    .dir("install/CAMLFront/lib").get().asFile
val frontJavaToolchains = frontProject.extensions.getByType(JavaToolchainService::class.java)

val packageVersion = project.providers.gradleProperty("camlVersion").orElse("dev")
val packageRelease = project.providers.gradleProperty("camlRelease").orElse("1")
val packagingDirectory = project.rootProject.layout.projectDirectory.dir("packaging").asFile
val packagesDirectory = project.rootProject.layout.buildDirectory.dir("packages").get().asFile
val linuxPackageDirectory = packagesDirectory.resolve("linux")
val linuxInputDirectory = linuxPackageDirectory.resolve("input")
val linuxAppImageParent = linuxPackageDirectory.resolve("app-image")
val linuxAppImage = linuxAppImageParent.resolve("CAML")
val linuxRoot = linuxPackageDirectory.resolve("root")
val debRoot = linuxPackageDirectory.resolve("deb-root")
val linuxZuluNoticesDirectory = linuxPackageDirectory.resolve("zulu-notices")
val debOutput = linuxPackageDirectory.resolve("caml-launcher_${packageVersion.get()}-${packageRelease.get()}_amd64.deb")
val rpmTopDirectory = linuxPackageDirectory.resolve("rpmbuild")
val rpmOutput = linuxPackageDirectory.resolve("caml-launcher-${packageVersion.get()}-${packageRelease.get()}.x86_64.rpm")
val packageJdkHome = project.providers.gradleProperty("camlJdkHome")
val fallbackJdk = frontJavaToolchains.launcherFor {
    languageVersion.set(JavaLanguageVersion.of(25))
}

/**
 * 打进裁剪运行时的模块集，Linux 与 Windows 共用。
 *
 * <p>少列一个模块时，安装包只会在用户点开时抛 {@code ClassNotFoundException}，
 * 因此由 {@code smokeTestPackagedApp} 校验运行时 release 文件是否覆盖这里。
 */
val packagedRuntimeModules = "java.base,java.desktop,java.logging,java.management,java.naming," +
    "java.net.http,java.prefs,java.scripting,java.sql,java.xml," +
    "jdk.management,jdk.unsupported,jdk.jfr"

fun isLinuxHost(): Boolean = System.getProperty("os.name").lowercase().contains("linux")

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

fun readJdkRelease(home: File): Pair<String, String>? {
    val release = File(home, "release")
    if (!release.isFile) return null
    val text = release.readText()
    val implementor = Regex("IMPLEMENTOR=\"([^\"]*)\"")
        .find(text)?.groupValues?.get(1).orEmpty()
    val version = Regex("JAVA_VERSION=\"([^\"]*)\"")
        .find(text)?.groupValues?.get(1).orEmpty()
    return implementor to version
}

fun describeJdk(home: File): String {
    val release = readJdkRelease(home) ?: return "无 release 文件"
    return "IMPLEMENTOR=\"${release.first}\", JAVA_VERSION=\"${release.second}\""
}

/** 打包只接受 Zulu 25：既要自带 jpackage，也要满足供应商和版本要求。 */
fun isPackageJdk(home: File, forWindows: Boolean): Boolean {
    val jpackage = if (forWindows) File(home, "bin/jpackage.exe") else File(home, "bin/jpackage")
    if (!jpackage.isFile) return false
    val release = readJdkRelease(home) ?: return false
    return release.first.contains("Azul", ignoreCase = true) && release.second.startsWith("25")
}

/** 在候选根目录下按最多两层查找 JDK（形如 <root>/<vendor>/<jdk> 或 <root>/<jdk>）。 */
fun jdkCandidatesUnder(root: File): List<File> {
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

/** 常见 JDK 安装位置；用于在 IDE 里直接点任务、拿不到 -PcamlJdkHome 时自动兜底。 */
fun jdkSearchRoots(): List<File> {
    val roots = mutableListOf<File>()
    System.getenv("ZULU_HOME")?.trim()?.takeIf { it.isNotEmpty() }?.let { roots += File(it) }
    val userHome = File(System.getProperty("user.home"))
    roots += File(userHome, ".jdks")
    roots += File(userHome, ".sdkman/candidates/java")
    roots += File(userHome, ".gradle/jdks")
    if (isWindowsHost()) {
        listOf("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA").forEach { name ->
            System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() }?.let { base ->
                listOf("Zulu", "Azul", "Programs/Zulu", "Eclipse Adoptium", "Microsoft").forEach {
                    roots += File(base, it)
                }
            }
        }
    } else {
        roots += File("/usr/lib/jvm")
        roots += File("/usr/lib64/jvm")
        roots += File("/opt")
    }
    return roots
}

fun discoverPackageJdks(forWindows: Boolean): List<File> = jdkSearchRoots()
    .flatMap { jdkCandidatesUnder(it) }
    .distinctBy { it.absolutePath }
    .filter { isPackageJdk(it, forWindows) }

/**
 * 隐式候选：显式没有配置 camlJdkHome 时依次尝试。
 *
 * <p>在 IDE 里直接点打包任务时无法附加 -PcamlJdkHome，且 Gradle daemon 的 JAVA_HOME
 * 往往是 IDE 自身的 JDK（可能不是 Zulu 25），因此这里把 PATH 上的 jpackage、
 * Gradle 工具链和常见安装目录都当作候选，逐个用 isPackageJdk 校验。
 */
fun implicitPackageJdkCandidates(forWindows: Boolean): List<Pair<File, String>> {
    val candidates = mutableListOf<Pair<File, String>>()

    findExecutable(if (forWindows) "jpackage.exe" else "jpackage")?.let { jpackage ->
        jpackage.parentFile?.parentFile?.let { candidates += it to "PATH 中的 jpackage" }
    }
    System.getenv("JAVA_HOME")?.trim()?.takeIf { it.isNotEmpty() }?.let {
        candidates += File(it) to "JAVA_HOME"
    }
    runCatching { fallbackJdk.get().metadata.installationPath.asFile }.getOrNull()?.let {
        candidates += it to "Gradle 工具链"
    }
    discoverPackageJdks(forWindows).forEach { candidates += it to "自动发现" }

    return candidates.distinctBy { it.first.absolutePath }
}

/**
 * 解析打包用的 JDK。
 *
 * <p>显式 `-PcamlJdkHome` 必须可靠：指向非 Zulu 25 的 JDK 时直接失败，避免打出版权文本
 * 与运行时不一致的包。没有显式配置时按 implicitPackageJdkCandidates 的顺序挑第一个合格的，
 * 因此在 IDE 里直接点任务、JAVA_HOME 指向别的 JDK 也能自动找到本机 Zulu 25。
 */
fun resolvePackageJdkHome(forWindows: Boolean): File {
    val platformLabel = if (forWindows) "Windows" else "Linux"
    val expectedJdk = "Zulu JDK 25（Azul Systems）"
    val configured = packageJdkHome.orNull?.trim()?.takeIf { it.isNotEmpty() }

    if (configured != null) {
        val home = File(configured)
        if (isPackageJdk(home, forWindows)) return home
        throw GradleException(
            "$platformLabel 发布包必须使用 $expectedJdk 构建，" +
                "避免把不可再分发的 JDK 打进安装包，并保证 packaging/licenses 中的许可文本与实际运行时一致。" +
                " camlJdkHome 当前指向：${home.absolutePath}（${describeJdk(home)}）。" +
                " 请改为 -PcamlJdkHome=<Zulu 25 路径>，或在 ~/.gradle/gradle.properties 中设置 camlJdkHome。"
        )
    }

    val rejected = mutableListOf<String>()
    for ((home, origin) in implicitPackageJdkCandidates(forWindows)) {
        if (isPackageJdk(home, forWindows)) {
            project.logger.lifecycle("打包使用 $origin 的 JDK：${home.absolutePath}")
            return home
        }
        if (home.isDirectory) {
            rejected += "  - $origin: ${home.absolutePath}（${describeJdk(home)}）"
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
            appendLine("  - 命令行：-PcamlJdkHome=<Zulu 25 路径>")
            appendLine("  - IDE 里点任务：在 ~/.gradle/gradle.properties 写入 camlJdkHome=<Zulu 25 路径>")
            appendLine("  - 或设置环境变量 JAVA_HOME / ZULU_HOME 指向 Zulu 25")
        }.trimEnd()
    )
}

fun validatePackageVersion(version: String) {
    if (!version.matches(Regex("[0-9]+(\\.[0-9]+)*"))) {
        throw GradleException(
            buildString {
                appendLine("camlVersion 必须是数字和点组成的版本号，例如 1.2.3；当前值：$version")
                appendLine("发布包必须显式提供版本号，未传 -PcamlVersion 时按 dev 处理并在此失败：")
                appendLine("  tag v1.2.3 → ./gradlew packageLinux -PcamlVersion=1.2.3")
                appendLine("  tag v1.2.3 → .\\gradlew.bat packageWindows -PcamlVersion=1.2.3")
                appendLine("Gradle 不读取 Git tag；tag 只在 CI 中被解析成 -PcamlVersion。")
            }.trimEnd()
        )
    }
}

fun validateLinuxArchitecture() {
    val architecture = System.getProperty("os.arch").lowercase()
    if (architecture != "amd64" && architecture != "x86_64") {
        throw GradleException("当前 Linux 打包仅支持 x86_64/amd64；当前架构：$architecture")
    }
}

fun installedSizeKb(root: File, excluded: File? = null): Long {
    var bytes = 0L
    root.walkTopDown()
        .filter { it.isFile }
        .filter { excluded == null || !it.toPath().startsWith(excluded.toPath()) }
        .forEach { bytes += it.length() }
    return (bytes + 1023) / 1024
}

fun copyExecutable(source: File, target: File) {
    target.parentFile.mkdirs()
    Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    target.setExecutable(true, false)
    target.setReadable(true, false)
}

/** 删除只读文件：jpackage 产出的 exe/msi 带只读属性，Windows 上直接删除会 AccessDenied。 */
fun deleteReadOnly(file: File) {
    if (!file.exists()) return
    file.setWritable(true)
    if (file.isFile && !file.delete()) {
        throw GradleException("无法删除旧产物：${file.absolutePath}")
    }
}

fun copyTree(source: File, target: File) {
    source.walkTopDown().forEach { file ->
        val relative = file.relativeTo(source).path
        val destination = File(target, relative)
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
        }
    }
}

fun digest(file: File, algorithm: String): String {
    val messageDigest = MessageDigest.getInstance(algorithm)
    file.inputStream().use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            messageDigest.update(buffer, 0, read)
        }
    }
    return messageDigest.digest().joinToString("") { "%02x".format(it) }
}

fun writeMd5sums(root: File, debianDirectory: File) {
    val lines = mutableListOf<String>()
    Files.walk(root.toPath()).use { paths ->
        paths.filter { Files.isRegularFile(it) }
            .filter { !it.startsWith(debianDirectory.toPath()) }
            .forEach { path ->
                val relative = root.toPath().relativize(path).toString()
                    .replace(File.separatorChar, '/')
                lines += "${digest(path.toFile(), "MD5")}  $relative"
            }
    }
    lines.sort()
    File(debianDirectory, "md5sums").writeText(lines.joinToString("\n") + "\n")
}

fun isWindowsHost(): Boolean = System.getProperty("os.name").lowercase().contains("win")

fun validateWindowsArchitecture() {
    val architecture = System.getProperty("os.arch").lowercase()
    if (architecture != "amd64" && architecture != "x86_64") {
        throw GradleException("当前 Windows 打包仅支持 x64/amd64；当前架构：$architecture")
    }
}

/** EXE/MSI 的 ProductVersion 只接受 major.minor.build，且每段 0-255。 */
fun validateWindowsVersion(version: String) {
    val parts = version.split('.')
    if (parts.size < 1 || parts.size > 3) {
        throw GradleException(
            "Windows 安装包的版本号必须是 major.minor.build 形式（每段 0-255）；当前值：$version"
        )
    }
    for (part in parts) {
        val number = part.toIntOrNull()
        if (number == null || number !in 0..255) {
            throw GradleException(
                "Windows 安装包的版本号必须是 major.minor.build 形式（每段 0-255）；当前值：$version"
            )
        }
    }
}

/** jpackage 生成 exe/msi 时依赖 WiX Toolset，提前给出可读的错误提示。 */
fun requireWix() {
    if (findExecutable("wix") == null &&
        findExecutable("light") == null &&
        findExecutable("candle") == null) {
        throw GradleException(
            "未找到 WiX Toolset。请安装 WiX 3.14 或 WiX 4.0.4+ 并把 bin 目录加入 PATH：" +
                "https://wixtoolset.org/docs/download/ 。" +
                " 只想要免安装包时改用 :packageWindowsPortable（不需要 WiX）。"
        )
    }
}

val windowsPackageDirectory = packagesDirectory.resolve("windows")
val windowsInputDirectory = windowsPackageDirectory.resolve("input")
val windowsZuluNoticesDirectory = windowsPackageDirectory.resolve("zulu-notices")
val windowsLicensesDirectory = windowsPackageDirectory.resolve("licenses")
val windowsAppImageParent = windowsPackageDirectory.resolve("app-image")
val windowsAppImage = windowsAppImageParent.resolve("CAML")
val windowsIcon = windowsPackageDirectory.resolve("caml.ico")
val windowsExeOutput = windowsPackageDirectory.resolve(
    "caml-launcher-${packageVersion.get()}-${packageRelease.get()}-windows-x64.exe"
)
val windowsPortableOutput = windowsPackageDirectory.resolve(
    "caml-launcher-${packageVersion.get()}-${packageRelease.get()}-windows-x64-portable.zip"
)

/**
 * 固定的升级 UUID：jpackage 用它识别“同一产品的不同版本”，
 * 一旦发布就不能再改，否则新版本会与旧版本并存而不是升级。
 */
val windowsUpgradeUuid = "6f1c2b4a-8f2d-4e57-9d3a-1b7c5e9a2f60"

fun scaleIcon(source: BufferedImage, size: Int): BufferedImage {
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

fun littleEndian(value: Int): ByteArray = byteArrayOf(
    (value and 0xFF).toByte(),
    ((value shr 8) and 0xFF).toByte(),
    ((value shr 16) and 0xFF).toByte(),
    ((value shr 24) and 0xFF).toByte()
)

/** 把一张 ARGB 位图编码成 ICO 中的 32bpp DIB 数据（含 AND 掩码）。 */
fun icoImageData(image: BufferedImage): ByteArray {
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
            data.write(argb and 0xFF)                // B
            data.write((argb shr 8) and 0xFF)        // G
            data.write((argb shr 16) and 0xFF)       // R
            data.write((argb ushr 24) and 0xFF)      // A
        }
    }

    // AND 掩码全 0（透明度由 alpha 通道表达），每行按 4 字节对齐。
    val maskRow = ByteArray(((width + 31) / 32) * 4)
    repeat(height) { data.write(maskRow) }

    data.flush()
    return out.toByteArray()
}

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

fun runPackagingProcess(command: List<String>, workingDirectory: File, label: String) {
    val exitCode = ProcessBuilder(command)
        .directory(workingDirectory)
        .inheritIO()
        .start()
        .waitFor()
    if (exitCode != 0) {
        throw GradleException("$label 失败（退出码 $exitCode）：${command.joinToString(" ")}")
    }
}

/** 把诊断文本写进 GitHub Actions 的 Run Summary（本地运行时静默跳过）。 */
fun appendStepSummary(text: String) {
    val target = System.getenv("GITHUB_STEP_SUMMARY")?.trim().orEmpty()
    if (target.isEmpty()) return
    runCatching { File(target).appendText(text + System.lineSeparator()) }
}

/**
 * 运行外部进程，同时打印并收集输出。
 *
 * <p>冒烟校验失败时必须能自证原因：把子进程的 stdout/stderr 一起收集起来，
 * 失败时写进 Run Summary，否则 CI 上只能看到 “Process completed with exit code 1”。
 */
fun runPackagingProcessCaptured(
    command: List<String>,
    workingDirectory: File,
    label: String,
    sink: MutableList<String>
): Int {
    sink += "```text"
    sink += "\$ ${command.joinToString(" ")}"
    val process = ProcessBuilder(command)
        .directory(workingDirectory)
        .redirectErrorStream(true)
        .start()
    process.inputStream.bufferedReader().useLines { lines ->
        lines.forEach { line ->
            println(line)
            sink += line
        }
    }
    val exitCode = process.waitFor()
    sink += "exit code = $exitCode"
    sink += "```"
    if (exitCode != 0) {
        throw GradleException("$label 失败（退出码 $exitCode）")
    }
    return exitCode
}

// 子脚本共享的打包上下文。入口脚本保留共享路径与辅助函数，平台脚本只注册任务。
extra["camlPackageVersion"] = packageVersion
extra["camlPackageRelease"] = packageRelease
extra["camlPackageJdkHome"] = packageJdkHome
extra["camlPackagingDirectory"] = packagingDirectory
extra["camlPackagesDirectory"] = packagesDirectory
extra["camlPackagedRuntimeModules"] = packagedRuntimeModules
extra["camlFrontMainJarName"] = frontMainJarName
extra["camlFrontMainClass"] = frontMainClass
extra["camlFrontInstallLibDirectory"] = frontInstallLibDirectory

extra["camlLinuxPackageDirectory"] = linuxPackageDirectory
extra["camlLinuxInputDirectory"] = linuxInputDirectory
extra["camlLinuxAppImageParent"] = linuxAppImageParent
extra["camlLinuxAppImage"] = linuxAppImage
extra["camlLinuxRoot"] = linuxRoot
extra["camlDebRoot"] = debRoot
extra["camlLinuxZuluNoticesDirectory"] = linuxZuluNoticesDirectory
extra["camlDebOutput"] = debOutput
extra["camlRpmTopDirectory"] = rpmTopDirectory
extra["camlRpmOutput"] = rpmOutput

extra["camlWindowsPackageDirectory"] = windowsPackageDirectory
extra["camlWindowsInputDirectory"] = windowsInputDirectory
extra["camlWindowsZuluNoticesDirectory"] = windowsZuluNoticesDirectory
extra["camlWindowsLicensesDirectory"] = windowsLicensesDirectory
extra["camlWindowsAppImageParent"] = windowsAppImageParent
extra["camlWindowsAppImage"] = windowsAppImage
extra["camlWindowsIcon"] = windowsIcon
extra["camlWindowsExeOutput"] = windowsExeOutput
extra["camlWindowsPortableOutput"] = windowsPortableOutput
extra["camlWindowsUpgradeUuid"] = windowsUpgradeUuid

extra["camlIsLinuxHost"] = { isLinuxHost() }
extra["camlIsWindowsHost"] = { isWindowsHost() }
extra["camlFindExecutable"] = { name: String -> findExecutable(name) }
extra["camlReadJdkRelease"] = { home: File -> readJdkRelease(home) }
extra["camlDescribeJdk"] = { home: File -> describeJdk(home) }
extra["camlIsPackageJdk"] = { home: File, forWindows: Boolean -> isPackageJdk(home, forWindows) }
extra["camlJdkCandidatesUnder"] = { root: File -> jdkCandidatesUnder(root) }
extra["camlJdkSearchRoots"] = { jdkSearchRoots() }
extra["camlDiscoverPackageJdks"] = { forWindows: Boolean -> discoverPackageJdks(forWindows) }
extra["camlImplicitPackageJdkCandidates"] = { forWindows: Boolean ->
    implicitPackageJdkCandidates(forWindows)
}
extra["camlResolvePackageJdkHome"] = { forWindows: Boolean -> resolvePackageJdkHome(forWindows) }
extra["camlValidatePackageVersion"] = { version: String -> validatePackageVersion(version) }
extra["camlValidateLinuxArchitecture"] = { validateLinuxArchitecture() }
extra["camlValidateWindowsArchitecture"] = { validateWindowsArchitecture() }
extra["camlValidateWindowsVersion"] = { version: String -> validateWindowsVersion(version) }
extra["camlInstalledSizeKb"] = { root: File, excluded: File? -> installedSizeKb(root, excluded) }
extra["camlCopyExecutable"] = { source: File, target: File -> copyExecutable(source, target) }
extra["camlDeleteReadOnly"] = { file: File -> deleteReadOnly(file) }
extra["camlCopyTree"] = { source: File, target: File -> copyTree(source, target) }
extra["camlDigest"] = { file: File, algorithm: String -> digest(file, algorithm) }
extra["camlWriteMd5sums"] = { root: File, debianDirectory: File ->
    writeMd5sums(root, debianDirectory)
}
extra["camlRunPackagingProcess"] = { command: List<String>, workingDirectory: File, label: String ->
    runPackagingProcess(command, workingDirectory, label)
}
extra["camlAppendStepSummary"] = { text: String -> appendStepSummary(text) }
extra["camlRunPackagingProcessCaptured"] = {
        command: List<String>, workingDirectory: File, label: String,
        sink: MutableList<String> ->
    runPackagingProcessCaptured(command, workingDirectory, label, sink)
}
extra["camlRequireWix"] = { requireWix() }
extra["camlWriteIco"] = { target: File, source: BufferedImage, sizes: List<Int> ->
    writeIco(target, source, sizes)
}

pluginManager.apply("caml.packaging.linux")
pluginManager.apply("caml.packaging.windows")
pluginManager.apply("caml.packaging.reporting")
pluginManager.apply("caml.packaging.smoke")

