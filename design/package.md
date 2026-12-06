# CAML 打包与发布

> 本文按当前 `gradle/packaging.gradle.kts`、`packaging/` 和 GitHub Actions 重写，最后核对时间：2026-12-04；基线提交：`31d2f72`。

## 1. 边界

打包分为三层：

1. `:CAMLFront:assemble` / `:CAMLFront:installDist`：生成普通 Java 应用及运行时 jar。
2. jpackage：用 Zulu 25 生成自带裁剪运行时的 app-image。
3. 平台外壳：Deb/RPM、Windows EXE/ZIP、许可证、图标和校验文件。

发布包不包含 Minecraft 客户端 jar、assets、libraries 或任何游戏资源。

## 2. 版本参数

Gradle 属性：

- `camlVersion`：**默认 `dev`**，未显式传入时打包任务直接失败；
- `camlRelease`：默认 `1`；
- `camlJdkHome`：打包用 Zulu 25 JDK。

Linux/Deb/RPM 版本允许数字与点；Windows EXE 的 ProductVersion 额外要求 1–3 段且每段 0–255。

当前项目自身构建版本仍是 `1.0-SNAPSHOT`，打包版本由 `camlVersion` 独立提供。
两者不联动：`project.version` 只决定 jar 等产物名，应用内版本不看它。

> **Gradle 不从 Git tag 推断版本**，版本只由 `-PcamlVersion` 注入；未显式传入时按 `dev` 处理，
> `validatePackageVersion` 会失败并给出可复制的命令与 tag 对应关系。`v*` tag 只在 CI 中作为版本输入，
> 由 workflow 解析后传给 `-PcamlVersion`；`smokeTestPackagedApp` 断言 app-image 内版本与该值一致。
> 应用内版本由 `CAMLVersion` 模块读取 `caml-version.properties`，见 [version.md](version.md)。

CI 中非 tag 构建（分支 push / PR / 手动运行）的版本号统一来自 **`.github/next-version.txt`**：

- `build.yml` 的 `identity` job 读取该文件、校验格式，并要求它**严格大于**已发布的最高 `v*` tag；
- 两个 Package workflow 的 `version` 入参由此传入，非 tag 路径**不再写死 `1.0.0`**，
  入参缺失时直接失败而不是兜底；
- 发版后**必须**把该文件改成下一个版本号：release job 会把这条提醒写进 Run Summary；
  不改的话下一次分支构建会因“版本必须大于已发布最高 tag”直接失败（这是刻意的，
  避免分支产物继续复用刚发布的版本号）；
- tag 路径完全忽略该文件，版本只取 `GITHUB_REF_NAME`。

这条规则解决的是"分支产物自称 `1.0.0`、而 `1.0.1` 已发布"的失真：版本号必须能回答
"这个包比线上新还是旧"，否则更新检查会把开发包判成旧版本。

## 3. 打包 JDK

只接受 **Azul Zulu 25**：

- `release` 中 `IMPLEMENTOR` 含 `Azul`；
- `JAVA_VERSION` 以 `25` 开头；
- 存在 `bin/jpackage` / `bin/jpackage.exe`。

显式 `-PcamlJdkHome=<path>` **必须可靠**：指向非 Zulu 25 的 JDK 时直接失败，
避免打出版权文本与实际运行时不一致的包。

未显式配置时按以下顺序挑第一个合格的 JDK，不合格的候选直接跳过、不报错：

1. `PATH` 上的 `jpackage` 反推所在 JDK；
2. `JAVA_HOME`；
3. Gradle 工具链解析到的 JDK 25；
4. 常见安装位置：`ZULU_HOME`、`~/.jdks`、`~/.sdkman/candidates/java`、`~/.gradle/jdks`，
   Windows 的 `ProgramFiles` / `ProgramFiles(x86)` / `LOCALAPPDATA` 下的
   Zulu、Azul、Eclipse Adoptium、Microsoft 目录，Linux 的 `/usr/lib/jvm`、
   `/usr/lib64/jvm`、`/opt`。

全部候选都不合格时，报错会列出已检查的路径和三种解决办法。所以在 IDE 里直接点打包任务也能用，
只要本机存在 Zulu 25；想固定某个 JDK 时，在用户级 `~/.gradle/gradle.properties` 写入
`camlJdkHome=<Zulu 25 路径>`，不必改仓库文件。

## 4. 发布输入

运行输入：

- `:CAMLFront:installDist` 生成的 `lib/*.jar`；
- 项目 `LICENSE`；
- `packaging/licenses/*`；
- Zulu `DISCLAIMER`、`readme.txt`；
- JDK runtime 的 `legal/*`；
- `packaging/icons/*`；
- Linux desktop 文件、启动脚本、copyright、postinst/postrm；
- Windows 由 `caml-512.png` 生成的多尺寸 `.ico`。

生成的 `caml.properties` 会按构建环境写入：

- CurseForge Key 的 XOR+Base64 混淆值（不是安全边界）；
- Microsoft OAuth Client ID。

相关环境变量：

- `CURSEFORGE_API_KEY`
- `CAML_MICROSOFT_CLIENT_ID`

## 5. 通用 JavaFX/JDK 模块

Linux 和 Windows app-image 都使用：

```text
--module-path $APPDIR
--add-modules javafx.controls,javafx.fxml
--enable-native-access=ALL-UNNAMED,javafx.graphics
-Djavafx.enablePreview=true
-Djavafx.suppressPreviewWarning=true
```

jlink 保留模块：

```text
java.base,java.desktop,java.logging,java.management,java.naming,
java.net.http,java.prefs,java.scripting,java.sql,java.xml,
jdk.management,jdk.unsupported,jdk.jfr
```

jlink 选项：

```text
--strip-native-commands --strip-debug --no-man-pages --no-header-files
```

## 6. Linux 任务图

```text
stageLinuxInput
  → packageLinuxAppImage
  → stageLinuxZuluNotices
  → stageLinuxRoot
      ├─ stageDebRoot → packageDeb
      └─ packageRpm
  → packageLinux
```

辅助任务：

- `cleanLinuxPackages`：删除 Linux 打包中间/产物目录；
- `stageLinuxInput`：收集 CAMLFront 运行时 jar；
- `packageLinuxAppImage`：生成 `build/packages/linux/app-image/CAML`；
- `stageLinuxZuluNotices`：复制 Zulu 通知；
- `stageLinuxRoot`：生成 deb/rpm 共用根目录；
- `stageDebRoot`：Debian 根目录；
- `packageDeb` / `packageRpm`：调用 `dpkg-deb` / `rpmbuild`；
- `packageLinux`：生成 deb、rpm 和 SHA256SUMS。

Linux 任务只在 Linux 主机执行；当前只支持 x86_64/amd64。

## 7. Linux 安装内容

安装根：

```text
/opt/caml-launcher/          app-image + 自带裁剪 JDK/JavaFX
/usr/bin/caml                启动脚本，exec /opt/caml-launcher/bin/CAML
/usr/share/applications/caml.desktop
/usr/share/icons/hicolor/256x256/apps/caml.png
/usr/share/icons/hicolor/512x512/apps/caml.png
/usr/share/doc/caml-launcher/
/usr/share/licenses/caml-launcher/
```

许可证目录包含：

- `CAML-GPL-3.0-only.txt`；
- `packaging/licenses/*`；
- Zulu `DISCLAIMER` 和 `readme.txt`；
- JDK `legal/*`。

Debian `control` 当前依赖：

```text
libc6, libgtk-3-0, libx11-6, libxext6, libxrender1, libxtst6, libxi6,
libxxf86vm1, libgl1, fontconfig, libfreetype6, libasound2
```

RPM 当前依赖：

```text
glibc, gtk3, libX11, libXext, libXrender, libXtst, libXi, libXxf86vm,
mesa-libGL, fontconfig, freetype, alsa-lib
```

注意：两套依赖都**没有**声明 `xrandr`/`xorg-xrandr`。LWJGL 2 的 `xrandr` 缺失由应用内启动预检提示处理，用户可自行安装；CAML 也会检查 `~/.local/bin`。

postinst/postrm 只尝试更新 desktop database 和 icon cache，失败不影响安装/卸载。

## 8. Linux 产物

目录：`build/packages/linux/`

```text
caml-launcher_<version>-<release>_amd64.deb
caml-launcher-<version>-<release>.x86_64.rpm
SHA256SUMS.txt
```

CI 在 Ubuntu 22.04（glibc 2.35）构建，以提高跨发行版兼容性。

安装：

```bash
sudo apt install ./caml-launcher_<version>-<release>_amd64.deb     # Debian / Ubuntu
sudo dnf install ./caml-launcher-<version>-<release>.x86_64.rpm    # Fedora / RHEL
```

安装后应用与裁剪运行时都位于 `/opt/caml-launcher/`，卸载只删除安装目录。

## 9. Windows 任务图

```text
stageWindowsInput
generateWindowsIcon
stageWindowsZuluNotices → stageWindowsLicenses
  ├─ packageWindowsAppImage → packageWindowsPortable
  └─ packageWindowsExe（独立再跑一次 jpackage）
packageWindows = packageWindowsExe + packageWindowsPortable
```

`packageWindowsExe` 与 `packageWindowsAppImage` 都直接依赖三个 staging 任务，各自调用一次
jpackage（`--type exe` 与 `--type app-image`），因此 EXE 不依赖 app-image 的中间产物。

辅助任务：

- `cleanWindowsPackages`；
- `generateWindowsIcon`：PNG → 多尺寸 ICO；
- `stageWindowsZuluNotices` / `stageWindowsLicenses`；
- `stageWindowsInput`；
- `packageWindowsAppImage`；
- `packageWindowsPortable`：不需要 WiX；
- `packageWindowsExe`：需要 WiX；
- `packageWindows`：EXE + ZIP + SHA256SUMS；
- `smokeTestPackagedApp`：读取 app-image 的 `*.cfg` 启动后端，并校验裁剪运行时。

Windows 任务只在 Windows 主机执行；当前只支持 x64/amd64。

## 10. Windows 安装包

EXE 安装包参数：

- per-machine 安装；
- 固定升级 UUID `6f1c2b4a-8f2d-4e57-9d3a-1b7c5e9a2f60`，发布后不可改；
- 创建开始菜单项；
- 安装时提示是否创建快捷方式，默认勾选；
- 允许选择安装目录；
- 附带许可证文件、图标和帮助 URL；
- 使用 WiX Toolset 3.14 或兼容版本。

便携包直接压缩 app-image，不需要 WiX，适合免安装试用。解压后是单层 `CAML/` 目录，
双击 `CAML.exe` 运行；应用数据仍写在 `%USERPROFILE%\.caml`，游戏目录仍是 `%USERPROFILE%\.minecraft`。

产物目录：`build/packages/windows/`

```text
caml-launcher-<version>-<release>-windows-x64.exe
caml-launcher-<version>-<release>-windows-x64-portable.zip
SHA256SUMS.txt
```

EXE 安装后的布局：

```text
C:\Program Files\CAML\           应用与内置 JDK/JavaFX
C:\Program Files\CAML\app\       应用 jar 与 licenses/（含 Zulu/ 许可文本）
C:\Program Files\CAML\runtime\   裁剪后的 Java 运行时
```

卸载只删除安装目录，保留 `%USERPROFILE%\.caml` 与游戏数据。

## 11. 汇总任务

```bash
./gradlew collectPackages
```

只依赖当前平台可执行的包任务，并把当前已有产物汇总到：

```text
build/packages/SHA256SUMS.txt
```

条目带 `linux/` 或 `windows/` 前缀，可直接在 `build/packages` 下运行 `sha256sum -c SHA256SUMS.txt`。

## 12. GitHub Actions

### 12.1 `Build`

- 触发：所有分支 push、PR、手动、`v*` tag；
- `build` 使用 `ubuntu-latest` / `windows-latest` OS matrix，矩阵单元都使用 Zulu 25 并跑全量测试（当前 141 个测试类、628 个用例）；
- Linux 单元执行 `xvfb-run ./gradlew test :CAMLFront:distZip`
  （`distZip` 必须一起跑，否则上传 debug distribution 的步骤永远拿不到文件）；
- Windows 单元执行 `.\gradlew.bat test`；失败时按操作系统上传独立测试报告；
- 注入 `CURSEFORGE_API_KEY`、`CAML_MICROSOFT_CLIENT_ID` secret；
- 打包 job 只在 PR、`main`/`crimson`/`namelessgod2008` 分支和 tag 上运行：普通功能分支
  push 只跑测试，避免每次 push 都占用 Linux 45 分钟 + Windows 60 分钟的 runner；
- `linux-packages` / `windows-packages` 依赖统一的 `build` 矩阵与 `identity` job；任一平台测试失败都不会产出安装包；
- `identity` job 从 `.github/next-version.txt`（非 tag）或 `GITHUB_REF_NAME`（tag）解析构建版本号并校验，
  非 tag 路径还要求该值严格大于已发布的最高 `v*` tag；
- tag 路径在两个平台打包完成后进入单一 `release` job，发布前再做幂等、单调性和 tag 指向校验。

### 12.2 `Package Linux`

- 可被 Build 调用、手动；不再由 tag 直接触发；
- Ubuntu 22.04，Zulu 25；
- 安装 `rpm`（`dpkg-deb` 由 runner 自带）；
- 版本来源：Build 在 tag 上调用时取 tag 去掉 `v`；手动触发时输入必填且无默认值；PR/分支构建由
  Build 的 `identity` job 从 `.github/next-version.txt` 传入，**缺失时直接失败**，不再兜底 `1.0.0`；
- 版本经环境变量传入并以 `^[0-9]+(\.[0-9]+)*$` 预先校验，带后缀的 tag（`v1.0.0-beta`）在解析阶段即失败；
- 打包并检查 deb/rpm；
- 调用根工程的 `smokeTestPackagedApp` 执行发布冒烟测试；
- 上传 `caml-linux-packages` artifact，不直接创建或上传 GitHub Release。

### 12.3 `Package Windows`

- 可被 Build 调用、手动；不再由 tag 直接触发；
- Windows runner，Zulu 25；
- 自动安装/定位 WiX 3.14，并校验 `light.exe` 存在；
- 打包 EXE 和 portable ZIP；
- 检查 EXE/ZIP；
- 调用根工程的 `smokeTestPackagedApp` 执行发布冒烟测试；
- 上传 `caml-windows-packages` artifact，不直接创建或上传 GitHub Release。

手动触发 Package workflow 只产出 artifact，不发布 Release。需要发布时从 tag 手动运行 `Build`。

### 12.4 发布编排

`Build` 的 `release` job 只在 `v*` tag 上运行，并等待 Linux/Windows package job 都成功：

1. checkout 完整 tag 历史；
2. 下载两个平台 artifact，把 `SHA256SUMS.txt` 分别改名为 `SHA256SUMS-linux.txt` 和
   `SHA256SUMS-windows.txt`；
3. 校验 tag 指向的 commit 等于**检出后的 `HEAD`**（不比较 `GITHUB_SHA`：注解标签的 push 事件里
   该值可能指向 tag 对象），并把 tag 类型与两个 SHA 写进 Run Summary；
4. 用全部 `v*` tag 的 `sort -V` 最大值检查版本单调性，当前版本必须严格更大；
5. 断言每个包文件名都含本次 tag 版本号，挡住"tag 是 `1.0.2`、产物还是 `1.0.1`"的错配；
6. 已存在同名 release 时默认失败；仅 `force_release=true` 允许继续覆盖资产；
7. 导入发布 GPG 私钥，对 `SHA256SUMS-linux.txt` 生成 `.asc` detached 签名，并导出公钥和指纹；
8. 创建 release 时显式 `--latest=false`，上传资产后回读两个校验和文件与 Linux 签名并验证，
   全部成功后才执行 `gh release edit --latest`。

`force_release` 是 `Build` 的 `workflow_dispatch` 布尔输入，默认 `false`，只在从 tag 手动运行时生效。

### 12.5 Linux GPG 签名

Release job 在发布前强制签名 Linux 最终校验和；缺少私钥会失败，不会上传未签名 Linux 产物。

GitHub Secrets：

| Secret | 必需 | 用途 |
|---|---|---|
| `CAML_GPG_PRIVATE_KEY` | 是 | ASCII-armored GPG 私钥 |
| `CAML_GPG_PASSPHRASE` | 否 | 私钥口令；无口令签名键可留空 |
| `CAML_GPG_KEY_ID` | 否 | 指定签名键；留空时使用导入后的第一个私钥 |

发布的 Linux 资产新增：

```text
SHA256SUMS-linux.txt
SHA256SUMS-linux.txt.asc
caml-release-key.asc
caml-release-key.fingerprint
```

用户验证：

```bash
gpg --import caml-release-key.asc
gpg --verify SHA256SUMS-linux.txt.asc SHA256SUMS-linux.txt
sha256sum -c SHA256SUMS-linux.txt
```

本地生成正式发布键（私钥文件不要提交）：

```bash
gpg --quick-generate-key "CAML Release Signing <release@example.invalid>" ed25519 sign 2y
fingerprint=$(gpg --with-colons --fingerprint "CAML Release Signing" \
  | awk -F: '/^fpr:/{print $10; exit}')
gpg --armor --export-secret-keys "$fingerprint" > caml-release-private.asc
gpg --armor --export "$fingerprint" > caml-release-key.asc
```

配置 GitHub Secrets：

```bash
gh secret set CAML_GPG_PRIVATE_KEY < caml-release-private.asc
gh secret set CAML_GPG_KEY_ID --body "$fingerprint"
gh secret set CAML_GPG_PASSPHRASE   # 有口令时输入；无口令签名键不要设置
```

配置完成后删除本地私钥导出文件，并把 `caml-release-key.asc` 与指纹提交到 README/仓库。

当前只签最终校验和，不修改 deb/rpm 包内容；RPM 内嵌签名和 APT/DNF 仓库元数据签名仍未实现。
推荐使用专用 Ed25519 GPG 发布键，主键离线保存，发布签名使用受保护环境或本地离线签名。
私钥不得提交到仓库或写入日志。生成正式密钥后，应把公钥与指纹同时写入 README/仓库；
只信任 release 内自带的公钥无法提供独立信任根。

### 12.6 发布冒烟测试

`./gradlew smokeTestPackagedApp` 读取 app-image 自己的 `*.cfg`，把其中的 `--module-path`
展开为实际路径后启动 `BackendSmoke`，因此校验用的 JVM 参数与安装包完全一致，
改 `--java-options` 时校验不会失效。

`packaging/smoke/BackendSmoke.java` 会断言 `CAMLBackend` 以命名模块加载，启动后端，检查 11 个内置语言和 `lang/zh_cn.json`。它专门捕获 jpackage 模块路径下跨 jar 资源不可见的问题，普通 classpath 单元测试无法覆盖。

> 同一类问题也覆盖了 `CAMLVersion`：版本资源必须由本模块的类读取，否则安装版会静默回退 `dev`。

任务在启动成功后还会校验裁剪运行时：

- `runtime/release` 的 `MODULES` 必须覆盖 `packagedRuntimeModules`（Linux 与 Windows 共用
  同一份模块列表）；少列模块只会在用户机器上抛 `ClassNotFoundException`；
- `runtime/bin/java(.exe)` 必须不存在，否则说明 `--strip-native-commands` 没生效。

启动前还会读取 app 目录中任一 jar 里的 `caml-version.properties`，断言 `caml.version`
等于 `-PcamlVersion`；不一致时任务失败，避免发出"应用自称 `dev`"的包。因此该任务必须与
打包使用同一个 `-PcamlVersion`，两个 workflow 都已显式传入。

### 12.7 真实客户端冒烟（手动）

`:CAMLBackend:realClientSmoke` 会下载真实客户端资源、启动真实客户端，并读取日志判定加载器与
主菜单是否就绪；日志写入 `build/real-client-smoke/logs/`。

- 只允许手动触发（`.github/workflows/real-client-smoke.yml`，超时 90 分钟），不进入普通 PR 测试；
- 默认固定 Fabric / Forge / NeoForge / Quilt / OptiFine 五个加载器，使用离线用户名，不读取正版账号；
- 通过 `CAML_REAL_CLIENT_LOADERS` 选择加载器，`CAML_REAL_CLIENT_SOURCE` 在
  `OFFICIAL` / `MIRROR` / `CUSTOM` 间切换下载源；
- `CAML_REAL_CLIENT_JAVA_<主版本>` 指定各游戏版本使用的 Java，缺失时直接报错；
- 冒烟下载使用 HTTP/1.1，避免 HTTP/2 连接复用把单个超时扩散到其它文件；
- GitHub Actions 默认使用 `OFFICIAL`，并通过 `CAML_REAL_CLIENT_DOWNLOAD_CONCURRENCY` 降低并发；
  完整 Gradle 输出写入该目录的 `gradle.log` 并上传为 artifact，失败时末尾 200 行写进 Actions Summary。

最近一次 Linux 云端 run 已跑通五个加载器。OptiFine 日志可能包含 Forge
`fmlearlydisplay` 的 `GL_INVALID_OPERATION in glBindTexture(non-gen name)`：这是 Forge 早期窗口
在独立 GL context 中绑定主上下文纹理名导致的上游噪声，不影响冒烟通过；当前尚未过滤日志。

Linux 本地手动运行：

```bash
CAML_REAL_CLIENT_SMOKE=true \
CAML_REAL_CLIENT_JAVA_17=/path/to/jdk17/bin/java \
CAML_REAL_CLIENT_JAVA_21=/path/to/jdk21/bin/java \
LIBGL_ALWAYS_SOFTWARE=1 \
xvfb-run -a -s "-screen 0 1280x720x24 +extension GLX +render -noreset" \
  ./gradlew :CAMLBackend:realClientSmoke
```

Windows 设好相同环境变量（`$env:CAML_REAL_CLIENT_SMOKE='true'` 等）后直接运行
`.\gradlew.bat :CAMLBackend:realClientSmoke`，不需要 xvfb。

### 12.8 失败诊断

`build` 的 Linux/Windows 矩阵单元在失败时会把 JUnit XML 里的失败用例名和首行断言消息写进 Run Summary，
两个打包 job 则在打包前把 `JAVA_HOME`、JDK 的 `IMPLEMENTOR`/`JAVA_VERSION` 以及
`jpackage`/`jlink`/`javac` 是否存在写进 Run Summary 并运行 `printPackagingJdk`。
这两块信息足以区分“用例本身跨平台”与“runner 上的 JDK 不含 jpackage / 供应商不符”，
不需要下载 artifact 才能定位。

PowerShell 步骤的脚本正文保持 ASCII：GitHub 把 `run` 保存为无 BOM 的 UTF-8，
非 ASCII 字符在 PowerShell 5.1 下会被按 ANSI 解码而破坏引号配对。

### 12.9 并发与超时

- `Build` 对分支/PR 使用 `cancel-in-progress: true`；tag 运行改为 `false`，避免取消正在进行的发布；
- 两个 `Package` workflow 用固定前缀 `caml-linux-packages-<ref>` /
  `caml-windows-packages-<ref>` 且 `cancel-in-progress: false`：
  被 `workflow_call` 调用时 `github.workflow` 是调用方名字，用它会让两个平台互相排队；
- `release` job 使用 `caml-release-<ref>` 且 `cancel-in-progress: false`，重复运行会排队，
  后到的运行由 release 已存在检查拒绝；
- 超时：每个 `build` 矩阵单元 30 分钟、Linux 打包 45 分钟、Windows 打包 60 分钟、发布 15 分钟。

## 13. 本地命令

Linux：

```bash
./gradlew packageLinux -PcamlJdkHome=/path/to/zulu-25 \
  -PcamlVersion=1.0.0 -PcamlRelease=1
```

Windows：

```powershell
.\gradlew.bat packageWindows "-PcamlJdkHome=$env:JAVA_HOME" `
  "-PcamlVersion=1.0.0" "-PcamlRelease=1"
```

冒烟校验（打包完成后，两个平台命令相同）：

```bash
./gradlew smokeTestPackagedApp      # 或 .\gradlew.bat smokeTestPackagedApp
```

清理：

```bash
./gradlew cleanLinuxPackages
./gradlew cleanWindowsPackages
```

## 14. 产物检查

Linux：

```bash
dpkg-deb -I build/packages/linux/*.deb
dpkg-deb -c build/packages/linux/*.deb >/dev/null
rpm --dbpath /tmp/caml-rpmdb -qpi build/packages/linux/*.rpm
sha256sum -c build/packages/linux/SHA256SUMS.txt
```

Windows：

```powershell
Get-ChildItem build/packages/windows/*.exe, build/packages/windows/*.zip
Get-Content build/packages/windows/SHA256SUMS.txt
```

## 15. 常见故障

- **找不到合适 JDK**：运行 `printPackagingJdk`，确认 Zulu 25 和 `camlJdkHome`。
- **Linux 缺少 `dpkg-deb`**：安装 `dpkg`。
- **Linux 缺少 `rpmbuild`**：安装 `rpm-tools` / `rpm`。
- **Windows 缺少 WiX**：安装 WiX 3.14 或 4.0.4+，或只跑 `packageWindowsPortable`。
- **EXE 版本无效**：版本必须 1–3 段且每段 0–255。
- **安装后启动即找不到语言**：检查是否用模块路径启动、是否执行了 `BackendSmoke`。
- **Linux 旧版 Forge 启动崩溃于显示模式**：安装 `xorg-xrandr`/`xrandr`/`x11-xserver-utils`，或确保 `~/.local/bin/xrandr` 可用。

## 16. 维护规则

- 不得把非 Zulu 25 JDK 打入正式包。
- 新增运行时依赖时同步更新：
  - `packaging/licenses/THIRD-PARTY-NOTICES.md`；
  - `ProjectDependencyService`；
  - About 页显示。
- 不得打包 Minecraft 客户端、assets、libraries 或游戏资源。
- 修改升级 UUID 会让新旧版本并存。
- 修改 `camlVersion`/`camlRelease` 后重新生成校验文件。
- 打 tag 发布后立刻把 `.github/next-version.txt` 提到更大的版本号，否则后续分支构建会失败。
- 发布 tag 前先跑 `./gradlew test` 和当前平台打包任务。
- 修改 `--add-modules` 时必须同步 `packagedRuntimeModules`（Linux/Windows 共用），
  并运行 `smokeTestPackagedApp` 确认裁剪运行时的 `MODULES` 覆盖该列表。