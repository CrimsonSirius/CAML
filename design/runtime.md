# CAML 游戏 Java 运行时

> 最后核对：2026-12-09；基线：`11fc1e3`。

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
启动器运行时。

## 2. 数据结构

- `JavaCandidate`：路径、版本、major、vendor、架构、位数、JDK/JRE、手动、可用、禁用。
- `JavaRuntime`：已选运行时。
- `JavaCompatibilityCheck`：推荐 major、实际 major、路径、建议列表、`hasJava`。
- `JavaVersionAdvice`：建议等级、消息键、参数。
- `ManagedJavaManifest`：托管 Java 安装元数据。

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

## 5. 识别 Java

- 优先执行 `java -XshowSettings:properties -version` 解析 properties。
- 进程探测失败时回退 `release` 文件。
- `JavaRuntimeParser` 解析版本、vendor、os.arch、java.vm.name。
- 架构/位数用于匹配 natives 和运行时。

## 6. 合并与排序

- 同一路径去重。
- 可用/禁用状态合并。
- 自动选择按 major 距离、架构、JDK/JRE、vendor 评分。
- `findClosest` 用于没有完全匹配时的最接近运行时。

## 7. 托管 Java 仓库

- 位于 `<data>/java/<platform>/<name>/`，`JavaLocator` 使用同一个 `<data>/java` 根。
- 支持 JDK/JRE、Temurin/Zulu/Liberica/GraalVM/Corretto/Semeru 等 Fooyjay 发行版。
- 安装后写 manifest，扫描时识别。
- 非默认 `dataDirectory` 下托管仓库会进入自动扫描。

## 8. Java 下载

`JavaDownloadService`：

- 查询 Foojay Disco；
- 按 major/发行版/包类型分组；
- 下载归档并校验 SHA-1/SHA-256/SHA-512；
- 解压到托管仓库。

已知缺口：解压没有条目数/大小上限，取消令牌只覆盖下载阶段；临时目录/名称并发可能碰撞。

## 9. 归档解压

`JavaArchiveExtractor` 支持 ZIP/TAR（含 tar.gz/tar.xz 由调用方解压）。

- 拒绝路径穿越；
- 处理 symlink/hardlink；
- 解析 PAX 长路径；
- 不提供与 Modpack/World 同级的总量限制。

## 10. 自动与手动选择

- `AUTO`：从扫描结果选择最接近要求。
- `MANUAL`：使用保存的路径。
- 手动路径不可用/无法识别时抛出结构化启动错误。
- 禁用路径从候选列表移除，但可重新启用。

## 11. Linux 启动提示

旧版 LWJGL 2 可能需要 `xrandr`；缺少时前端显示提示，不阻止启动。
deb/rpm 当前未声明 xrandr 系统依赖；AUR PKGBUILD 已声明 `xorg-xrandr`。

## 12. 测试

已覆盖：Java 要求、版本建议、扫描缓存、探测回退、禁用路径、最接近运行时选择。
缺口：Java 下载校验/解压取消、解压上限、临时目录并发、进程探测大输出/超时。
