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

object PackagingSupport {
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

    fun validatePackageVersion(version: String) {
        if (!VERSION_PATTERN.matches(version)) {
            throw GradleException(
                "camlVersion 必须是数字和点组成的版本号，例如 1.2.3；当前值：$version"
            )
        }
    }

    fun installedSizeKb(root: File, excluded: File? = null): Long {
        var total = 0L
        root.walkTopDown().forEach { file ->
            if (file.isFile && file != excluded && excluded?.let { !file.startsWith(it) } != false) {
                total += file.length()
            }
        }
        return (total + 1023) / 1024
    }

    fun copyExecutable(source: File, target: File) {
        target.parentFile.mkdirs()
        Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        target.setExecutable(true)
    }

    fun copyTree(source: File, target: File) {
        source.walkTopDown().forEach { file ->
            val destination = File(target, file.relativeTo(source).invariantSeparatorsPath)
            if (file.isDirectory) {
                destination.mkdirs()
            } else {
                destination.parentFile.mkdirs()
                Files.copy(
                    file.toPath(), destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.COPY_ATTRIBUTES
                )
                if (file.canExecute()) {
                    destination.setExecutable(true)
                }
            }
        }
    }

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

    fun writeMd5sums(root: File, debianDirectory: File) {
        val lines = root.walkTopDown()
            .filter { it.isFile && !it.startsWith(debianDirectory) }
            .map { file ->
                val relative = file.relativeTo(root).invariantSeparatorsPath
                "${digest(file, "MD5")}  $relative"
            }
            .sorted()
            .toList()
        File(debianDirectory, "md5sums").writeText(lines.joinToString("\n") + "\n")
    }

    fun deleteReadOnly(file: File) {
        if (file.exists()) {
            file.setWritable(true)
            if (!file.deleteRecursively()) {
                throw GradleException("无法删除文件：${file.absolutePath}")
            }
        }
    }

    fun appendStepSummary(text: String) {
        val target = System.getenv("GITHUB_STEP_SUMMARY")?.trim().orEmpty()
        if (target.isEmpty()) return
        runCatching { File(target).appendText(text + System.lineSeparator()) }
    }

    fun writeIco(target: File, source: BufferedImage, sizes: List<Int>) {
        val images = sizes.map { icoImageData(scaleIcon(source, it)) }
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)

        data.write(byteArrayOf(0, 0, 1, 0))
        data.write(byteArrayOf(sizes.size.toByte(), 0))

        var offset = 6 + 16 * sizes.size
        sizes.forEachIndexed { index, size ->
            val dimension = if (size >= 256) 0 else size
            data.write(dimension)
            data.write(dimension)
            data.write(0)
            data.write(0)
            data.write(byteArrayOf(1, 0))
            data.write(byteArrayOf(32, 0))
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
            graphics.setRenderingHint(
                RenderingHints.KEY_RENDERING,
                RenderingHints.VALUE_RENDER_QUALITY
            )
            graphics.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON
            )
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

    private fun icoImageData(image: BufferedImage): ByteArray {
        val width = image.width
        val height = image.height
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)

        data.write(littleEndian(40))
        data.write(littleEndian(width))
        data.write(littleEndian(height * 2))
        data.write(byteArrayOf(1, 0))
        data.write(byteArrayOf(32, 0))
        data.write(littleEndian(0))
        data.write(littleEndian(width * height * 4))
        repeat(4) { data.write(littleEndian(0)) }

        for (y in height - 1 downTo 0) {
            for (x in 0 until width) {
                val argb = image.getRGB(x, y)
                data.write(argb and 0xFF)
                data.write((argb shr 8) and 0xFF)
                data.write((argb shr 16) and 0xFF)
                data.write((argb ushr 24) and 0xFF)
            }
        }

        val maskRow = ByteArray(((width + 31) / 32) * 4)
        repeat(height) { data.write(maskRow) }

        data.flush()
        return out.toByteArray()
    }

    private val VERSION_PATTERN = Regex("[0-9]+(\\.[0-9]+)*")
}
