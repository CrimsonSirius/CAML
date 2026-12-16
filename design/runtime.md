# CAML 游戏 Java 运行时

> 最后核对：2026-12-17。

## 1. 范围

这里管理游戏 Java，不是启动器自身运行的 Java 25。启动器 JDK 与游戏 Java 是两套运行时。

```text
VersionInfo.javaVersion / loader
        ↓
JavaVersionAdvisor
        ↓
JavaLocator.discover
        ↓
JavaRuntime
        ↓
ProcessLauncher
```

`JavaLocator` 的游戏自动扫描排除启动器 `java.home`；手动添加的 Java 会明确参与自动选择。
Forge/NeoForge/OptiFine installer 是工具型子进程，使用 `discoverForTools()`，仍可使用
启动器运行时。OptiFine 安装桥要求 Java 17，安装器运行时会在工具 Java 中过滤低于 17 的版本，
再按游戏版本需求选择；游戏启动仍使用原有选择规则。

## 2. 数据结构

- `JavaCandidate`：组合 `JavaRuntime`，附加手动、可用、禁用标记；保留原有字段访问器。
- `JavaRuntime`：已选运行时。
- `JavaCompatibilityCheck`：推荐 major、组合的 `JavaRuntime`、建议列表、`hasJava`；保留
  实际 major/路径访问器。
- `JavaVersionAdvice`：建议等级、消息键、参数。
- `ManagedJavaManifest`：托管 Java 安装元数据。
- `PlatformInfo`：统一的操作系统、架构、位数与 Foojay 参数。

## 3. Java 要求

`JavaRequirement.from(VersionInfo)` 读取 `javaVersion.majorVersion`；缺失时按版本/加载器回退。
`JavaVersionAdvisor` 处理：

- manifest 要求；
- Forge/NeoForge 建议；
- 旧版 LaunchWrapper 上限；
- 旧版 Linux 建议。

建议是软建议，后端不硬拒绝；前端负责停止/强制启动/强制安装确认。
`allowIncompatibleJava` 参数贯穿到 `LaunchPlanner` 后当前未使用，属于待清理参数。

## 4. 扫描来源

`JavaLocator.candidates()`：

- `JAVA_HOME`；
- `PATH` 中的 `java`/`javaw`；
- 常见 JDK 目录；
- `<data>/java` 托管仓库；
- 用户手动添加的 Java。

扫描结果缓存 60 秒；手动添加、安装、禁用路径会显式失效。`discoverForTools()` 不缓存，
只用于 installer 工具选择。
手动添加路径由 `setManualPaths()` 注入，自动 `discover()`、`findSuitable()` 和
`findClosest()` 都能看到；禁用状态仍然优先。
`discoverCandidates(manualPaths, selectedPath)` 复用 `setDisabledPaths()` 的配置；
`discoverManagedCandidates()` 包含不可探测的托管候选并标记禁用，`ManagedJavaRepository`
共享同一候选入口。托管仓库的 `.tmp` staging 由 `ManagedJavaLayout` 统一排除。

## 5. 识别 Java

- 优先执行 `java -XshowSettings:properties -version` 解析 properties。
- 进程探测失败时回退 `release` 文件。
- `JavaRuntimeParser` 解析版本、vendor、os.arch、java.vm.name；架构/位数归一化委托
  `PlatformInfo`。
- `RuleEvaluator`、`JavaPlatform`、`ManagedJavaRepository` 共用同一平台识别结果。

## 6. 合并与排序

- 同一路径去重。
- 可用/禁用状态合并。
- `JavaRuntimeSelector` 统一自动最佳选择、精确匹配和 `findClosest` 排序；启动与 installer
  保持原有调用链和回退顺序。

## 7. 托管 Java 仓库

- 位于 `<data>/java/<platform>/<name>/`，`JavaLocator` 使用同一个 `<data>/java` 根。
- 支持 JDK/JRE、Temurin/Zulu/Liberica/GraalVM/Corretto/Semeru 等 Fooyjay 发行版。
- 安装后写 manifest，扫描时识别。
- 非默认 `dataDirectory` 下托管仓库会进入自动扫描。
- 安装名称通过原子标记预留，目标通过 `createOnly` / `createDirectory` 发布；`.tmp` 不参与扫描。

## 8. Java 下载

`JavaDownloadService`：

- 查询 Foojay Disco；
- 按 major/发行版/包类型分组；
- 下载归档并校验 SHA-1/SHA-256/SHA-512；
- 解压到托管仓库，解压阶段继承取消令牌和 `ArchiveExtractionGuard`。

已知缺口：临时归档使用唯一文件名和安装名称预留，但进程异常退出后遗留的 `.installing` 标记
不会被自动识别为陈旧预留。

## 9. 归档解压

`JavaArchiveExtractor` 支持 ZIP/TAR（含 tar.gz/tar.xz 由调用方解压）。

- 拒绝路径穿越；
- 处理 symlink/hardlink；
- 解析 PAX 长路径；
- 注入 `ArchiveExtractionGuard` 与 `DownloadCancellationToken`，限制条目数、单条目和总量；
- tar 使用定长复制，与 ZIP 共用同一套限制和取消检查。

## 10. 自动与手动选择

- `AUTO`：从扫描结果选择最接近要求。
- `MANUAL`：使用保存的路径。
- 手动路径不可用/无法识别时抛出结构化启动错误。
- 禁用路径从候选列表移除，但可重新启用。

## 11. Linux 启动提示

旧版 LWJGL 2 可能需要 `xrandr`；缺少时前端显示提示，不阻止启动。
deb/rpm 当前未声明 xrandr 系统依赖；AUR PKGBUILD 已声明 `xorg-xrandr`。

## 12. 测试

已覆盖：Java 要求、版本建议、扫描缓存、探测回退、禁用路径、最接近运行时选择、`.tmp` 排除、
不可探测托管候选、解压限制/取消和原子名称预留。
缺口：Java 下载校验的在线集成、进程探测大输出/超时、遗留预留标记恢复。
