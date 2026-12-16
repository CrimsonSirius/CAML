package org.chs.camlauncher.gradle

import java.io.File

/**
 * 打包目录布局。
 *
 * <p>此前这些路径在 `caml.packaging.gradle.kts` 里算完、再逐个塞进 `extra` 传给平台脚本，
 * 同一套命名规则要在多处拼。现在集中在这里，平台脚本按 `layout.linux` / `layout.windows`
 * 取用——deb 用下划线、rpm 用连字符这类细节只写一次。</p>
 */
class PackagingLayout(
    val packagingDirectory: File,
    val packagesDirectory: File,
    val licenseFile: File,
    appName: String,
    version: String,
    release: String,
) {
    /** `packaging/licenses/`：随包分发的第三方许可文本。 */
    val licensesDirectory = File(packagingDirectory, "licenses")

    /** `packaging/icons/`。 */
    val iconsDirectory = File(packagingDirectory, "icons")

    /** 冒烟校验用的源文件。 */
    val smokeSource = File(packagingDirectory, "smoke/BackendSmoke.java")

    val linux = LinuxLayout(File(packagesDirectory, "linux"), appName, version, release)

    val windows = WindowsLayout(File(packagesDirectory, "windows"), appName, version, release)
}

/** Linux 打包路径。 */
class LinuxLayout(
    val packageDirectory: File,
    appName: String,
    version: String,
    release: String,
) {
    val inputDirectory = File(packageDirectory, "input")
    val appImageParent = File(packageDirectory, "app-image")
    val appImage = File(appImageParent, appName)
    val rootDirectory = File(packageDirectory, "root")
    val debRoot = File(packageDirectory, "deb-root")
    val debianDirectory = File(debRoot, "DEBIAN")
    val zuluNoticesDirectory = File(packageDirectory, "zulu-notices")
    val rpmTopDirectory = File(packageDirectory, "rpmbuild")
    val archiveOutput = File(packageDirectory, "caml-launcher-$version-linux-x64.tar.gz")
    val debOutput = File(packageDirectory, "caml-launcher_$version-${release}_amd64.deb")
    val rpmOutput = File(packageDirectory, "caml-launcher-$version-$release.x86_64.rpm")
    val rpmBuiltOutput =
        File(rpmTopDirectory, "RPMS/x86_64/caml-launcher-$version-$release.x86_64.rpm")
    val checksumsFile = File(packageDirectory, "SHA256SUMS.txt")
}

/** Windows 打包路径。 */
class WindowsLayout(
    val packageDirectory: File,
    appName: String,
    version: String,
    release: String,
) {
    val inputDirectory = File(packageDirectory, "input")
    val zuluNoticesDirectory = File(packageDirectory, "zulu-notices")
    val licensesDirectory = File(packageDirectory, "licenses")
    val appImageParent = File(packageDirectory, "app-image")
    val appImage = File(appImageParent, appName)
    val iconFile = File(packageDirectory, "caml.ico")
    val exeJpackageDirectory = File(packageDirectory, "exe-jpackage")
    val exeOutput = File(packageDirectory, "caml-launcher-$version-$release-windows-x64.exe")
    val portableOutput =
        File(packageDirectory, "caml-launcher-$version-$release-windows-x64-portable.zip")

    /** jpackage 直接产出的文件名，之后由 `packageWindowsExe` 改名到 [exeOutput]。 */
    val builtExe = File(exeJpackageDirectory, "$appName-$version.exe")
    val checksumsFile = File(packageDirectory, "SHA256SUMS.txt")
}

