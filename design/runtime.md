# CAML 游戏 Java 运行时

> 本文按当前 `runtime` 包与相关启动逻辑重写，最后核对时间：2026-12-03；基线提交：`8be1a4c`。

## 1. 范围

这里管理的是**游戏 Java**，不是启动器自身运行的 Java 25。启动器自带裁剪 JDK，游戏 Java 由扫描、手动指定或 CAML 托管仓库提供。

主要流程：

```text
VersionInfo.javaVersion / 游戏版本 / loader
        │
        ▼
JavaVersionAdvisor ──> JavaLocator.discover
        │                   │
        │                   ├─ 系统/JAVA_HOME/PATH
        │                   ├─ 常见 JDK 目录
        │                   └─ ~/.caml/java 嵌套仓库
        │
        ├─ 自动模式：按推荐范围排序，允许选择最接近的 Java
        └─ 手动模式：使用用户指定路径
```

## 2. 数据结构

`JavaRuntime` 是已识别的运行时：

- `executable`：`java`/`java.exe` 路径；
- `version`、`majorVersion`；
- `vendor`；
- `architecture`（规范化为 `x86_64`、`x86`、`arm64` 等）；
- `bits`；
- `jdk`：同目录存在 `javac` 时为 JDK，否则视为 JRE。

`JavaCandidate` 是设置页展示项，额外包含 `manual`、`available` 和 `disabled`。不可用或已禁用的路径仍保留为候选，便于用户发现、修复或重新启用；禁用项不会参与自动启动选择。

## 3. Java 要求

`JavaRequirement.from(VersionInfo)`：

- 读取版本 JSON 的 `javaVersion.majorVersion`；
- 缺失时回退 Java 8；
- 架构取当前系统架构；
- 位数取当前 JVM 数据模型，无法读取时 x86 视为 32 位，其余视为 64 位。

`isSatisfiedBy()` 只描述“精确匹配”：

- `runtime.majorVersion == requirement.majorVersion`；
- 架构完全相同；
- 要求位数大于 0 时位数相同。

`JavaVersionAdvisor` 根据版本 JSON、游戏版本和 Forge/NeoForge 组合给出推荐主版本、软下限和
旧版 Java 上限；后端不按主版本硬拒绝，自动模式先按建议排序，找不到精确版本时使用最接近的
可用 Java。建议非空时，前端会显示阻塞确认窗口，用户可选择停止或强制启动/安装；旧版
LaunchWrapper、Linux 旧版 native 和 Forge/NeoForge 组合的版本差异都在这里给出提示。

## 4. 扫描来源

`JavaLocator.discover()` 会检查：

- 当前 `java.home`；
- `JAVA_HOME`；
- `PATH` 中所有 `java`/`java.exe`；
- `~/.jdks`；
- `~/.gradle/jdks`；
- `~/.sdkman/candidates/java`；
- `~/.caml/java`，最多向下扫描 6 层，识别 `<platform>/<name>/bin/java` 和 macOS 的 `Contents/Home/bin/java`；
- Linux：`/usr/lib/jvm`、`/usr/java`、`/opt`；
- Windows：`ProgramFiles` 下 Java/Adoptium/Zulu/Microsoft 等目录、`LOCALAPPDATA/Programs`。

扫描结果默认缓存 60 秒；设置页“重新扫描”、手动添加 Java、安装 Java 和修改禁用路径都会显式
失效缓存，避免一次启动连续触发多轮全机扫描。

托管仓库必须递归扫描，因为 CAML 实际布局是：

```text
~/.caml/java/linux-x86_64/zulu-8-jdk/bin/java
```

而不是 `~/.caml/java/<name>/bin/java`。这一规则保证 Java 管理页安装的旧版 Java 能被自动启动流程看到。

## 5. 识别 Java

对每个候选执行：

```text
java -XshowSettings:properties -version
```

合并 stdout/stderr，读取：

- `java.version`；
- `java.vendor`；
- `java.home`；
- `os.arch`；
- `sun.arch.data.model`。

识别有 20 秒超时（CI 上冷启动 JVM 明显慢于本机）。子进程输出由独立线程先读干净再等待退出：
`-XshowSettings:properties` 的输出包含 `java.class.path`，在 Windows 上很容易超过管道缓冲区，
先 `waitFor` 再读会直接死等到超时。

进程探测失败（无法执行、超时、退出码非 0、输出无法解析、被安全软件拦截）时，
回退读取 `<jdk>/release` 里的 `JAVA_VERSION`、`OS_ARCH`、`IMPLEMENTOR`，
只有两者都失败才忽略该候选。这样即使运行环境禁止起子进程，也仍能识别出可用的 Java。
`JavaRuntimeParser` 负责版本主号、架构和位数规范化。

Windows 启动时，如果同目录存在 `javaw.exe`，优先使用 `javaw.exe` 避免控制台窗口。

## 6. 扫描结果合并与排序

`discoverCandidates(manualPaths, selectedPath)`：

1. 扫描系统 Java；
2. 合并手动添加路径，同一真实路径只保留一项并标记 `manual=true`；
3. 标记已禁用路径 `disabled=true`；禁用项仍展示，但不参与自动启动选择；
4. 当前选中的路径即使无效也保留，标记 `available=false`；
5. 排序：可用优先、主版本降序、路径稳定排序。

设置页的“重新扫描”只刷新扫描结果，不丢弃手动项；Java 管理页提供“重新扫描 / 添加 Java / 下载 Java”，并可禁用或重新启用扫描到的 Java。

## 7. 托管 Java 仓库

路径：

```text
~/.caml/java/<platform>/<name>/
~/.caml/java/<platform>/<name>.json
```

`<platform>` 形如 `linux-x86_64`、`windows-x86_64`、`macos-arm64`。

`ManagedJavaRepository.install()`：

- 生成唯一安装名；
- 解压到临时目录；
- 若归档只有一个顶层目录，则将其移动为安装目录，否则把子项移入安装目录；
- 定位 `bin/java`（macOS 支持 `Contents/Home/bin/java`）；
- 设置可执行权限；
- 用 `JavaLocator.inspect()` 确认运行时可用；
- 写 `<name>.json` 清单；
- 任一步失败删除目标目录。

清单记录名称、发行版 ID/名称、JDK/JRE、主版本、完整 Java 版本、归档类型、文件名、校验值和安装时间。

## 8. Java 下载

`JavaDownloadService` 使用 Foojay Disco API v3：

```text
https://api.foojay.io/disco/v3.0
```

支持发行版：

- Eclipse Temurin；
- Azul Zulu；
- BellSoft Liberica；
- Oracle GraalVM；
- Amazon Corretto；
- IBM Semeru。

请求参数根据当前平台设置：

- OS：`windows`、`linux`、`macos`；
- 架构：`x64`、`x86`、`aarch64`；
- 归档：Windows `zip`，其他 `tar.gz`；
- 包类型：`jdk` 或 `jre`；
- `release_status=ga`；
- `directly_downloadable=true`；
- Linux 额外要求 `lib_c_type=glibc`。

每个主版本保留最新发行版版本，按主版本降序展示。下载时先请求包详情中的直接下载 URI 和 checksum；支持 SHA-1、SHA-256、SHA-512。校验通过后才解压安装。

Linux UI 会提示优先使用 `apt`、`dnf`、`pacman` 等包管理器；Windows 不显示该提示。

## 9. 归档解压

`JavaArchiveExtractor` 不引入额外压缩库：

- ZIP：`ZipInputStream`；
- TAR/GZIP：自行解析 tar 头、PAX/LongName、目录、普通文件、相对符号链接；
- 绝对路径、越界路径、指向根目录外的 symlink 被拒绝或跳过；
- 未知类型跳过。

这样无需 `tar` 命令即可处理 Adoptium/Zulu 等常见归档。

## 10. 自动选择与手动选择

设置值：

- `javaSelectionMode=auto|manual`；
- `selectedJavaPath`；
- `manualJavaPaths`。

自动模式在每次启动时从缓存的扫描结果重新按建议范围选择 Java，不固定某个旧路径。手动模式只使用用户选定路径；路径缺失或无法识别时抛出结构化启动错误，不静默回退。

自动选择使用 `JavaVersionAdvisor.selectBest()`：先按推荐范围、软下限和旧版上限打分，再优先
JDK、按路径稳定排序；没有平台匹配的运行时才报 `launch.javaRequirementNotFound`。禁用的
Java 不进入候选。禁用当前手动选中的 Java 时，前端会切回自动模式。

Java 下载不会在启动失败时自动触发；用户需进入 Java 管理页下载或手动添加。下载完成后仍由
同一设置页保存选择。

## 11. Linux 启动环境提示

`LaunchCompatibilityService` 检查：

- 系统是 Linux；
- 实例继承链中存在 LWJGL 2；
- `PATH` 与 `~/.local/bin` 都找不到可执行的 `xrandr`。

满足时前端显示应用内提示，列出 Arch/Debian/Fedora 等安装命令。提示不阻止启动，且启动任务在预检之前已经提交。

`ProcessLauncher` 会为游戏子进程把 `~/.local/bin` 前插到 `PATH`，让用户级安装的 `xrandr` 也能被 LWJGL 2 找到。

## 12. 测试与限制

测试覆盖：

- `JavaRequirementTest`
- `JavaRuntimeParserTest`
- `JavaLocatorTest`
- `JavaVersionAdvisorTest`
- `JavaArchiveExtractorTest`
- `LaunchCompatibilityServiceTest`

限制：

- 不自动下载缺失的 Java；启动前只做兼容性检查，需用户进入 Java 管理页下载或手动添加。
- 托管仓库只使用 Foojay 提供的 glibc Linux 包；musl/Alpine 不在当前筛选范围内。
- 托管 Java 归档解压没有条目数、单条目大小和总解压量上限；归档来自 Foojay 且带校验，但仍缺少与 Modpack/World 同级的资源上限。
- Java 下载未提供暂停/续传 UI；文件下载层仍支持断点续传。
- Windows 没有注册表级 JDK 全量枚举，只扫描常见目录与 PATH。
