# CAML 打包与发布

> 最后核对：2026-12-16。

## 1. 边界

1. `:CAMLFront:assemble` / `installDist`：普通 Java 应用和运行时 jar。
2. `CAMLVersion/build-logic/src/main/kotlin/caml.packaging*.gradle.kts`：预编译 convention plugin，
   注册 Linux/Windows 打包任务。
3. `CAMLVersion` 应用 `caml.packaging`，继续作为版本、更新和打包入口。
4. 打包上下文拆成类型化实现，都在
   `CAMLVersion/build-logic/src/main/kotlin/org/chs/camlauncher/gradle/`：

   | 文件 | 职责 |
   |---|---|
   | `CamlPackagingExtension.kt` | `camlPackaging` 扩展：版本、release、JDK、运行时模块、目录、app 项目 |
   | `PackagingLayout.kt` | 产物路径布局（`layout.linux` / `layout.windows`），命名规则只写一次 |
   | `JdkLocator.kt` | 打包 JDK 的候选发现、Zulu 25 校验与错误提示 |
   | `PackagingJdkValueSource.kt` | 把 JDK 解析推迟到任务执行期，配置阶段不再因本机环境失败 |
   | `PackagingSupport.kt` | 主机判断、版本/架构校验、文件复制、摘要、ICO 编码 |

   平台脚本只注册任务并读扩展；Windows 与冒烟、汇总脚本已不再使用 `extra`。
   Linux 平台脚本（`caml.packaging.linux.gradle.kts`）仍按旧约定从 `extra` 读取路径与辅助函数，
   由 `caml.packaging.gradle.kts` 末尾的「兼容桥」把类型化上下文映射成旧键；Linux 脚本迁移到扩展后
   该块可整段删除。
5. `CAMLVersion/build-logic/src/main/kotlin/org/chs/camlauncher/gradle/`：配置缓存友好的 Task 类。
6. 根项目提供同名任务别名，保持 README 与 CI 命令不变。
7. jpackage：Zulu 25 生成自带裁剪运行时的 app-image。
8. 平台外壳：deb/rpm、Windows EXE/ZIP、许可证、图标、校验文件、GPG 签名。

发布包不包含 Minecraft 客户端 jar、assets、libraries、游戏资源或 `CAMLLanguage` 生成器。
Linux/Windows 的输入收集阶段显式排除 `CAMLLanguage-*.jar`，`smokeTestPackagedApp` 也会拒绝
app-image 中出现该 jar。

## 2. 版本参数

- `-PcamlVersion`：默认 `dev`；打包任务在未显式传入时失败。
- `-PcamlRelease`：默认 `1`，用于 deb/rpm/EXE 的 release 段。
- `-PcamlJdkHome`：Zulu 25 JDK 根目录；显式指定时必须合格，否则打包失败。
- Gradle 不读取 Git tag；`v*` tag 只由 CI 解析为 `-PcamlVersion`。
- 三个参数只在 `camlPackaging` 扩展里解析一次；构建期 `caml-version.properties` 与包名同源，
  `caml.version` 插件不再另读一遍 `-PcamlVersion`。
- PowerShell 5.1 会把不带引号的 `-PcamlVersion=1.2.3` 拆成 `-PcamlVersion` 与 `.2.3`，
  报 `Task '.2.3' not found`；Windows 上统一写成 `"-PcamlVersion=1.2.3"`。

## 3. JDK 与运行时

- 构建 JDK 必须是可再分发的 Azul Zulu 25。
- 打包脚本校验 `release` 文件、`java.version` 和平台。
- JDK 解析放在 `PackagingJdkValueSource`，只在 `jpackage` / 许可证 staging 读取 `jdkHome` 时执行，
  因此配置阶段不会被本机 JDK 环境挡住。
- app-image 使用 `--strip-native-commands`。
- 运行时模块集由 `camlPackaging.runtimeModules` 维护；新增依赖时同步更新，
  `smokeTestPackagedApp` 会校验裁剪运行时的 `release` 是否覆盖它。
- 许可证 staging：CAML、JDK legal、JavaFX GPL-2.0 CE、GPL-3.0、Apache-2.0、BSD-3-Clause、
  Log4j NOTICE、第三方通知。

## 4. Linux

任务图：

```text
packageLinux
  → packageLinuxArchive
  → packageDeb
  → copyRpm
      → packageRpm
```

产物：

- `build/packages/linux/*.deb`
- `build/packages/linux/*.rpm`
- `build/packages/linux/caml-launcher-<版本>-linux-x64.tar.gz`
- `build/packages/linux/SHA256SUMS.txt`

安装内容：

- `/opt/caml-launcher/` app-image；
- `/usr/bin/caml` 启动脚本；
- `caml.desktop`；
- copyright、licenses、JDK legal。

deb/rpm 当前未声明 xrandr 系统依赖；AUR PKGBUILD 已声明 `xorg-xrandr`。Debian copyright 的
宽泛规则可能覆盖 JavaFX/CAML jar 的许可证，属于待修复合规项。

`caml-launcher-<版本>-linux-x64.tar.gz` 包含与 deb/rpm 相同的 Linux 根文件系统，顶层目录为
`caml-launcher-<版本>/`。AUR 的 `caml-launcher-bin` 从 GitHub Releases 下载该压缩包，使用
`packaging/aur/PKGBUILD.in` 渲染 `PKGBUILD`，不要求用户本机安装 Zulu 25。AUR 发布步骤见
`packaging/aur/README.md`。

AUR 预发布文件已准备：PKGBUILD 模板、0BSD 许可声明、安装脚本、版本渲染脚本和 CI `makepkg`
校验。AUR 新账号注册自 2026-06-15 关闭，2026-07-13 短暂恢复后再次关闭；截至 2026-12-03
仍无手动开户流程和恢复时间表，因此尚未创建 AUR 包或推送。

Linux 包通过 GitHub Releases 分发，没有 apt/rpm 软件源；包管理器不会自动发现或升级新版本。
启动器的更新检查只能提示新版本，deb/rpm 用户仍需手动下载并安装新包。AUR 包尚未发布，
不能通过 AUR helper 安装或升级。

## 5. Windows

任务图：

```text
packageWindows
  → packageWindowsExe
      → packageWindowsExeJpackage
  → packageWindowsPortable
```

产物：

- `build/packages/windows/*.exe`
- `build/packages/windows/*.zip`
- `build/packages/windows/SHA256SUMS.txt`

EXE 使用 WiX；Windows runner 需要 WiX 3.x。发布包未签名，SmartScreen 可能提示。

以上任务定义在 `:CAMLVersion`，根项目只提供同名别名；本地可执行例如
`./gradlew packageLinux --configuration-cache "-PcamlVersion=1.2.3"`（PowerShell 必须加引号：
`.\gradlew.bat packageWindows "-PcamlVersion=1.2.3"`）。

## 6. 汇总

```bash
./gradlew collectPackages
```

汇总到 `build/packages/`。产物检查：

```bash
(cd build/packages/linux && sha256sum -c SHA256SUMS.txt)
```

## 7. CI

### 7.1 Build

- Linux/Windows matrix：`test`，Linux 使用 Xvfb。
- Linux 额外构建 `distZip`。
- 上传测试报告、覆盖率、调试产物。
- 测试报告与覆盖率 artifact 用 `*/build/...` 通配覆盖全部模块（含 `CAMLVersion`），
  新增模块无需再改 workflow；两个 upload 步骤都设 `if-no-files-found: error`。

### 7.2 Package Linux / Windows

- 使用 Zulu 25。
- 解析版本和 release。
- 构建系统包。
- 运行 `smokeTestPackagedApp`。
- 在 Arch 容器中用 AUR PKGBUILD 执行 `makepkg`，上传 `caml-aur-package` artifact；CI 只构建
  校验，不自动推送 AUR。
- 上传 artifact。
- 打包任务由 `CAMLVersion/build-logic` 的自定义 Task 类执行，支持 `--configuration-cache`；
  Linux 已验证 `packageLinux`、`smokeTestPackagedApp` 和 `collectPackages`。

本地冒烟必须同时传 `-PcamlVersion`，与打包版本一致。

### 7.3 Release

- tag 先跑测试。
- 单一 release job，幂等/单调性/tag 指向校验。
- Linux 校验和（含 deb/rpm/app-image tar.gz）GPG detached 签名，上传公钥与指纹。
- 重复 release 默认失败；`force_release` 可覆盖资产。
- `gh release create` 用 `--latest=false` 建发布，资产上传并通过回读校验后才用 `gh release edit --latest` 设置 latest 指针。
- 该后置步骤失败时，GitHub 会回退为按 `created_at`（**发布所用提交的日期**）排序取最新：从最新提交发版不受影响；**从旧提交补发/重发时，新发布不会成为 latest**，`UpdateService` 查到的仍是更高版本。此时用 `force_release=true` 重跑（跳过 create、`--clobber` 覆盖资产）即可补设。

CI 从 Secret 导入私钥后没有断言其指纹等于 `packaging/keys/caml-release-key.fingerprint`，
属于待修复项。

### 7.4 真实客户端冒烟

手动 `real-client-smoke` workflow：

- Ubuntu 22.04；
- Zulu 25 + Java 17/21；
- Xvfb/Mesa；
- Fabric/Forge/NeoForge/Quilt/OptiFine；
- 缓存游戏资源；
- 上传日志和崩溃报告。

当前已通过 Linux 五加载器；原版、Windows、中文/空格路径和多 Java 版本仍待验证。

## 8. 常见故障

- `camlVersion` 未传入：打包任务失败，提示里给出可直接复制的命令（已带引号）。
- JDK 不是 Zulu 25：`jpackage` 任务在读取 `jdkHome` 时报错，并列出已检查的候选。
- WiX 缺失：只有 `packageWindowsExe` 失败（`verifyWix` 任务），`test` 与便携包不受影响。
- 缺少 `dpkg-deb` / `rpmbuild`：Linux 脚本仍在配置阶段检查并直接失败（原实现，未改动）。

## 9. 维护规则

- 依赖变更同步 `gradle/libs.versions.toml`、`THIRD-PARTY-NOTICES.md` 和许可证 staging。
- 不把游戏资源打入包。
- 修改任务名/产物路径同步 workflow、README 和本文。
- 发布前检查签名、校验和、许可证和 app-image 冒烟。
- AUR 发布前用 `packaging/aur/update-aur.sh` 重新生成 `PKGBUILD`/`.SRCINFO`，确认 tar.gz
  已在 GitHub Release 可下载；只提交 `PKGBUILD`、`.SRCINFO` 和安装脚本。
