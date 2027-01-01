# CAML 总体架构

> 最后核对：2027-01-01。
> 本文只描述当前实现；未来能力见 [roadmap.md](roadmap.md)。

## 1. 目标与硬边界

CAML 把协议、下载、安装、认证、Java、实例和进程启动集中在纯 Java 后端，把界面、状态绑定
和用户交互留在 JavaFX 前端。

- `CAMLBackend` 不 import JavaFX，不依赖 `CAMLFront`；版本号、版本比较与更新检查位于此模块。
- `CAMLFront` 不直接读写文件、不直接发 HTTP、不直接启动进程。
- `CAMLUI` 只包含 JavaFX 控件、布局和结构 CSS，不依赖后端。
- `CAMLLanguage` 只包含语言生成器和构建期工具；语言契约、`LanguageService` 和 11 套 JSON
  位于 `CAMLBackend` 的 `language` 包及资源中。
- `CAMLBuild` 只负责完整构建与发布打包编排（版本属性注入、Linux/Windows 打包、AUR 预发布包与
  打包冒烟）；不包含运行时 Java 代码，不被应用模块依赖；打包上下文（版本、目录、JDK、运行时模块）
  由 `camlPackaging` 扩展统一提供。

## 2. 模块与依赖

```text
CAMLFront ──> CAMLBackend
    │              │
    └──────────────┴──────> CAMLUI

CAMLLanguage（构建期生成器）──> 生成 CAMLBackend 的 lang/*.json
CAMLBuild（构建期编排）──> 生成 CAMLBackend 的版本属性并打包 CAMLFront
```

| 模块 | 职责 | 主要依赖 |
|---|---|---|
| `CAMLLanguage` | 语言生成器与构建期工具 | Gson |
| `CAMLBuild` | 构建期版本属性注入、Linux/Windows 打包编排、AUR 预发布包、打包冒烟 | Gradle/Kotlin build-logic；不进入运行时依赖 |
| `CAMLBackend` | 元数据、下载、安装、账号、语言运行时、版本号与更新检查、Java、实例、内容、启动 | Gson、Log4j API、TwelveMonkeys WebP |
| `CAMLUI` | 控件、页面宿主、缩放、结构 CSS | JavaFX Controls |
| `CAMLFront` | 应用入口、View、ViewModel、异步任务、日志展示 | CAMLBackend、CAMLUI、JavaFX |

`CAMLFront` 的 `ArchitectureBoundaryTest` 固化：后端不依赖 JavaFX/front/ui、UI 不依赖后端和
前端、前端不直接使用文件/HTTP/进程。

这些规则只约束模块级方向，不约束后端内部包无环或前端只依赖 `backend.api`。当前源码 import
图仍有 `metadata/runtime/download/io` 和 `modpack/mod/instance/loader` 两个包级强连通簇；
前端 36 个文件直接 import 了 129 个非 `backend.api` 类型，其中多数是按领域包放置的 DTO。

## 3. 后端包结构

| 包 | 职责 |
|---|---|
| `api` | `CAMLBackend` 组合根、七个 facade、`BackendStatus` |
| `auth` | 离线、微软、Yggdrasil、authlib-injector、账号存储 |
| `config` | `BackendConfig`、`BackendPaths`、单实例锁 |
| `download` | 下载公共契约：取消、监听、策略、进度阶段、校验回调 |
| `download.engine` | 单流/分片下载、重试、续传和本地写入 |
| `download.plan` | 版本文件与资源对象下载计划 |
| `error` | `BackendError`、`BackendException`、`BackendRuntimeException` |
| `instance` | 名称、布局、安装、内容检查 |
| `io` | `SafePaths`、`ArchiveExtractionGuard` |
| `json` | Gson 文件读写 |
| `language` | 语言运行时编排与状态快照 |
| `language.contract` | 语言标识、文本契约、事件与错误码 |
| `language.catalog` | 内置资源、JSON 解析、文件加载、语言发现与 locale |
| `language.install` | 内置语言文件同步 |
| `language.event` | 语言事件监听器分发 |
| `language.render` | 文案占位符渲染 |
| `launch` | 启动计划、classpath、参数、natives、virtual assets、进程、崩溃、预检 |
| `loader` | Fabric/Quilt/Forge/NeoForge/OptiFine |
| `log` | UI 日志 `latest.log` 与失败归档 |
| `metadata` | 清单、版本 JSON、规则、继承 |
| `mod` | Modrinth/CurseForge 搜索、详情、依赖、下载、图标 |
| `modpack` | Modrinth `.mrpack` 与 CurseForge ZIP |
| `runtime` | 游戏 Java 检测、要求、托管仓库、Foojay 下载 |
| `settings` | `settings.properties` 持久化 |
| `system` | 系统/设备/内存/依赖信息、目录/链接打开 |
| `theme` | CSS 主题扫描、默认主题复制、选择持久化 |
| `update` | GitHub latest 更新检查、结果模型与缓存 |
| `version` | 启动器版本号、解析与版本比较 |

### 3.1 CAMLBuild 与 build-logic

| 位置 | 职责 |
|---|---|
| `CAMLBackend.version` | `VersionInfo`、`Version`、`VersionOrder`、`BuildProperties` |
| `CAMLBackend.update` | GitHub latest release、24 小时缓存、更新结果与错误 |
| `CAMLBuild/build-logic` 的 `caml.version` / `caml.build-properties` | 构建期写入 `CAMLBackend` 的 `caml-version.properties` / `caml.properties` |
| `CAMLBuild/build-logic` 的 `caml.packaging.*` | Linux/Windows/AUR/冒烟任务与打包上下文 |
| `CamlPackagingExtension` | `camlPackaging` 扩展：版本、release、JDK、运行时模块、目录、app 项目 |
| `PackagingLayout` | 产物路径（`linux` / `windows`），命名规则只在一处 |
| `JdkLocator` / `PackagingJdkValueSource` | 打包 JDK 的候选发现、Zulu 25 校验与执行期延迟解析 |
| `PackagingSupport` | 主机判断、版本/架构校验、复制、摘要、ICO 编码 |

打包任务注册在 `:CAMLBuild`，被分发的应用是 `:CAMLFront`；两者通过扩展的
`appProjectPath` 与 `appTask("installDist")` 关联，插件里不再出现 `:CAMLFront` 字面量。

Linux 平台脚本 `caml.packaging.linux.gradle.kts` 仍按旧约定从 `extra` 取路径与辅助函数，
由 `caml.packaging.gradle.kts` 末尾的兼容桥供给，迁移后可整段删除。

## 4. 生命周期

`CAMLApplication.init()` 创建 `CAMLBackend(BackendConfig.defaults())` 并调用 `start()`。

`CAMLBackend.start()` 的顺序：

1. `BackendPaths.ensure()` 创建数据目录、`logs`、`cache`、`themes`、`java`、游戏目录和 `versions`。
2. `SingleInstanceLock.tryAcquire()` 获取单实例锁。
3. `BackendSettings.ensureThemes()` 复制缺失的内置主题并迁移旧主题。
4. `LatestLogService.start()` 打开 `logs/latest.log`。
5. `BackendSettings.initializeLanguage()` 同步内置语言并建立语言快照。
6. 读取自动游戏语言和更新检查模式。
7. `BackendDownloads.initialize()` 应用并发、解压限制和下载源。
8. `BackendJava.initialize()` 应用 Java 选择并恢复禁用路径。
9. `BackendAccounts.initialize()` 恢复账号状态。

`close()` 关闭日志、释放单实例锁。`start()` 的任何失败（`IOException` 或
`RuntimeException`）都会先归还单实例锁再抛出，且 `started` 保持 `false`，
因此修好环境后同一实例可以重新 `start()`，不会误报"CAML 已在运行"。
后端启动失败时保留可诊断日志；组合根构造器仍会读取
系统/设备信息，这是当前实现事实，后续应改为惰性 provider。

## 5. 七个领域 facade

`CAMLBackend` 暴露 `settings()`、`java()`、`accounts()`、`downloads()`、`instances()`、
`launch()`、`update()`。facade 构造器包私有，领域服务由组合根装配。

facade 目前按调用面聚合，不是窄端口：`BackendDownloads` 同时持有下载设置、版本清单、内容、
原版和各 loader 安装入口。每个 `CAMLBackend` 独立持有一个 `DownloadPolicyStore`，保存完整的
不可变 `DownloadPolicy` 与按来源代次递增的 `DownloadSourceSnapshot`；配置持久化成功后在同一
临界区原子发布，只影响之后捕获的新任务。Facade 在用户提交或入队时捕获一次
`DownloadTaskSnapshot`，显式重载将其传递给版本、Loader、整合包、内容与启动链路；显式执行路径
不得在任务中途再次读取 Store 或 `SettingsService`。兼容入口按层次区分：`VersionInstaller` 旧
入口在入口处冻结清单、普通下载计划与资源下载计划各自注入的来源及默认并发度，共享 Provider
复用同一次捕获，独立 Provider 保持各自来源，旧清单缓存沿用调用方指定的精确路径；其他底层
组件旧入口只冻结自身负责的默认参数，不保证跨组件任务级来源隔离（例如直接调用旧
`ModpackInstaller.install` 时，嵌套 Loader 与原版安装的来源可能在进入子安装器时才捕获）。需要
完整任务级策略隔离的调用方必须使用正式 Facade 或显式 `DownloadTaskSnapshot` 重载。不保留
`applyPolicy` 逐组件下发；`ArchitectureBoundaryTest` 固化执行组件与 Store/设置服务的边界。

典型返回：

- 同步 DTO 读取：设置、账号列表、实例详情、Java 候选；
- 可中断的阻塞操作：下载、安装、登录、启动、更新检查；
- 监听器/结构化事件：下载进度、进程日志、语言事件；
- 稳定错误：`BackendError(code, args)` 或实现 `BackendErrorCarrier` 的异常。

## 6. 数据目录

默认数据目录 `~/.caml`，默认游戏目录 `~/.minecraft`。

```text
~/.caml/settings.properties
~/.caml/theme.txt
~/.caml/themes/*.css
~/.caml/lang/*.json
~/.caml/logs/latest.log
~/.caml/cache/version_manifest_v2.json
~/.caml/cache/update.json
~/.caml/cache/mod-icons/
~/.caml/java/<platform>/<name>/
~/.caml/accounts/accounts.json
~/.caml/accounts/secret.key
~/.caml/accounts/servers.json
~/.caml/authlib-injector/1.2.5/
~/.minecraft/versions/<id>/
~/.minecraft/versions/.caml-version-install-*/
~/.minecraft/versions/.caml-modpack-stage-*/
~/.minecraft/versions/.caml-locks/
~/.minecraft/libraries/
~/.minecraft/assets/
```

版本隔离只有 FULL/NONE。FULL 让 `--gameDir` 指向版本目录；NONE 指向游戏根目录。
`libraries` 和 `assets` 始终来自根目录。整合包实例存在 `.caml-modpack.json` 时，启动和
实例内容入口强制 FULL；该策略统一由 `InstanceLayout` / `GameDataLayout` 判断。

## 7. 核心链路

### 7.1 下载

```text
BackendDownloads
  → DownloadPlanner / AssetDownloadPlanner
  → DownloadExecutor
  → FileDownloader（候选源/重试）
  → DownloadAttempt
      ├─ SingleStreamDownload
      └─ SegmentedDownload + SegmentResumeState
```

- 版本 JSON 必须带 SHA-1；文件下载校验 SHA-1；CurseForge 内容可回退 MD5。
- 先写 `.part`，校验后移动到目标；不支持 `ATOMIC_MOVE` 时降级为普通移动。
- `.part.json` 保存分片检查点；可恢复失败保留检查点，取消/终止性失败清理临时文件。
- 内容下载缺少 SHA-1 和 MD5 时拒绝写入。
- 请求级策略：`BackendDownloads` 与前端在提交/入队时捕获 `DownloadTaskSnapshot`（完整
  `DownloadPolicy` + `DownloadSourceSnapshot` + `sourceRevision`）；运行中切换并发、解压限制或
  来源不会改变已提交任务，新任务才使用新快照。队列和自动重试沿用任务原有候选列表，手动重试
  会重新捕获。
- 来源代次：仅来源模式或规范化自定义地址变化时递增 `sourceRevision`；修改并发或解压限制复用
  同一来源快照与代次。清单内存缓存按 `sourceRevision`、来源对象身份与请求发布序号隔离；
  Loader 内存缓存按 `(kind, gameVersion, sourceRevision)` 与成功请求序号隔离；清单磁盘缓存
  按来源模式与规范化地址的 SHA-256 摘要分目录，并由磁盘写入序号保护，不使用进程内
  `sourceRevision` 作为目录名。旧请求晚到不得覆盖新缓存。
- 不适用范围：纯 Mod 显式 URL 下载、图标、账号、Java 运行时包、更新检查以及使用显式 URL 与
  哈希的 Mod 更新不读取这份下载策略。

#### 前端受管下载任务

- 状态唯一来源：`DownloadTaskLifecycle` 持有 `DownloadTaskState` 和失败信息，`DownloadTaskTransitions`
  是六态转换表的唯一规则来源；`DownloadTask` 不保存重复的状态布尔字段。终态 `SUCCEEDED`、`FAILED`、
  `CANCELLED` 不可再写，`DownloadTask.dispatchTerminalOnce()` 保证终态监听只派发一次。
- 进度与展示：`DownloadTelemetry` 只聚合阶段、当前文件、字节数和文件数，输出不可变 `Snapshot`；
  `DownloadTaskPresentation` 统一投影进度：`QUEUED=0`、`SUCCEEDED=1`，字节总量可信时按字节计算并在
  仍有未完成项目时保留 0.99 上限，否则文件数量已知时按完成项比例，`RUNNING`/`CANCELLING` 无法计算时
  返回不确定进度，`FAILED`/`CANCELLED` 无法计算时返回 0。`TasksView`、`DownloadProgressView` 共用该
  投影，每帧/每行只读取一次 `DownloadTask.snapshot()`；累计栏仅在字节总量可信时显示分母，否则使用
  `download.progress.total` 只显示累计已下载量。
- 统一物理下载通道：包内 `DownloadChannel` 持有唯一下载登记锁、一个 `LinkedHashSet<Entry>` 活动集合和两个
  独立 volatile 关闭标志；`Entry` 只有 `ManagedDownload` 与 `LegacyDownloadAdapter` 两个实现，均保持对象身份。
  `submit(entry)` 在锁内按关闭标志和登记资格裁决并登记，释放锁后再执行唯一物理提交
  `executor.execute(entry.futureTask())`；`DownloadChannel`、`ManagedDownload`、`LegacyDownloadAdapter` 均不创建
  线程或执行器。`FrontendServices.newDownloadExecutor()` 仍是唯一单线程下载执行器，线程名为
  `caml-download-worker`。`ArchitectureBoundaryTest` 以字段级访问矩阵约束
  `FrontendServices.downloadExecutor` 与 `DownloadChannel.executor` 的合法来源：前者只允许构造器初始化/读取
  并传给通道以及 `shutdownDownloadChannel` 读取关闭，后者只允许构造器初始化与 `submit` 读取；前端只允许
  `DownloadChannel.submit` 保留一处物理 `ExecutorService.execute`，不得以 `executor.submit` 再次包装 `Entry`。
- 受管任务与 FX 交付：`VersionInstallViewModel`、`ContentDownloadViewModel` 通过 `DownloadTaskRunner.startManaged`
  调用 `FrontendServices.startManagedDownload`；先登记 `DownloadTaskList`，再经 `DownloadChannel.submit` 登记
  活动入口并物理提交。worker 进入 `ManagedDownload.runWork` 后经 `DownloadChannel.tryStart` /
  `Control.tryStart()` 进入 `RUNNING`；终态在 `finishTerminal` 中先从 `DownloadChannel` 移除活动登记，再通过
  `Platform.runLater` 在 FX 线程先派发一次终态监听，再调用成功/失败业务回调。旧 `runDownload` 和
  `TaskLane.DOWNLOAD` 经 `LegacyDownloadAdapter` 共用同一物理提交点，但仍返回 `AsyncTaskHandle`，不生成可见
  `DownloadTask` 六态记录。
- 旧任务完成顺序：`LegacyDownloadAdapter` 构造时创建唯一 `CompletableFuture` 和唯一 `FutureTask`；注销阶段
  `afterRemoval = completion.whenComplete(... -> DownloadChannel.remove)` 为业务通知的前置依赖，
  `FrontendServices.newTask` 的 `notifications` 只订阅 `afterRemoval()`，原始 `completion` 继续作为
  `AsyncTaskHandle` 逻辑句柄。`cancelForShutdown()` 以 `completion.cancel(false)` 的实际返回结果决定是否调用
  `futureTask.cancel(true)`，已完成业务的错误翻译不会被关闭快照迟到中断。
- 关闭协议：`shutdownManagedDownloads()` 只设置受管关闭标志并取消受管快照，不关闭旧入口和执行器；
  `FrontendServices.shutdown()` → `shutdownDownloadChannel()` 经 `DownloadChannel.closeAll()` 在同一临界区设置
  两个关闭标志、生成不可变快照、清空旧任务活动登记但保留运行中受管登记，锁外先取消受管再取消旧任务，最后
  finally 执行 `downloadExecutor.shutdown()`。受管 `deliver` 检查 `managedDownloadsShutdown`，旧业务回调经
  `whileDownloadChannelOpen` 检查 `downloadChannelShutdown`；关闭后尚未交付的 FX 回调被抑制，但任务终态保留。
- 快照职责：`DownloadTaskSnapshot` 是后端下载策略与来源快照，在修改版本/内容/整合包任务入队前捕获；
  `ContentInstallTarget` 是页面捕获的不可变安装目标（规范化绝对 `gameDirectory`、trim 后非空白
  `instanceId`、`VersionIsolationMode`），贯穿 `ModDetailView`、`ContentDetailViewModel`、
  `DownloadsViewModel`、`ContentDownloadViewModel` 的工作体与成功回调。二者互不替代；显式执行路径不得
  重新读取可变设置来确定目标或策略。
- 真实触发点：`DownloadsView` → `DownloadsViewModel.startVersionInstall`/`startVersionInstallNow` →
  `VersionInstallViewModel`；`ModDetailView` → `ContentDetailViewModel.currentInstallTarget`/`installAtTarget`
  → `DownloadsViewModel.startContentInstallAtTarget` → `ContentDownloadViewModel`；管理页单个 Mod 更新走
  `ManageInstancesView` → `HomeViewModel.startModUpdate` → `DownloadsViewModel.startModUpdate` →
  `ContentDownloadViewModel.startModUpdate` → `DownloadTaskRunner.startManaged`，登记 `DownloadTask` 六态
  受管任务。Mod 更新请求持有 `ModUpdateRequest` 与冻结的 `ContentInstallTarget`，但使用显式 `ModFile`
  下载地址与校验值，不捕获或重读 `DownloadTaskSnapshot`。
- 兼容入口：`InstanceContentViewModel.updateInstanceMod`（及 `HomeViewModel.updateInstanceMod` 转发）
  与 `DownloadsViewModel.downloadMod`/`downloadContent`/`installModpack` 仍走 `runDownload`，返回
  `AsyncTaskHandle`，不产生 `DownloadTask` 六态记录；它们经 `LegacyDownloadAdapter` 与受管任务共用
  `DownloadChannel` 的单一线程 `downloadExecutor`。旧管理页 Mod 更新链仍使用
  `BackendInstances.updateInstanceMod` 旧重载，不捕获 `DownloadTaskSnapshot`。目录扫描使用独立
  `TaskLane.DIRECTORY_SCAN` 和独立 `directoryScanExecutor`。
- 取消决策：

| 当前状态 | 取消入口 | token/执行动作 | 终态裁决 |
|---|---|---|---|
| `QUEUED` | `DownloadTask.cancel()` 或受管 `requestCancel()` | 直接转 `CANCELLED`，`token.cancel()`，已受理时取消排队 `FutureTask`；工作体不进入，成功/失败业务回调不执行 | `CANCELLED`；队列继续处理下一项 |
| `RUNNING` | `DownloadTask.cancel()` | `RUNNING → CANCELLING`，`token.cancel()` 并请求 `FutureTask.cancel(true)`；只发送一次取消信号 | 工作体退出后按实际结果：正常返回 `SUCCEEDED`，取消类异常 `CANCELLED`，独立错误 `FAILED` |
| `CANCELLING` | 再次取消 | 返回 `IGNORED`，不重复中断或改写状态 | 继续等待后端 finally/工作退出，不提前终态 |
| `SUCCEEDED` / `FAILED` / `CANCELLED` | 任意取消 | 不修改 token，不允许再次写入 | 原终态保持不变 |

### 7.2 安装

- 原版：staging 写版本 JSON/client/libraries/assets → 校验 → 发布。
- Fabric/Quilt：元数据 → staging → loader 库暂存 → 短时共享库写事务 → 校验 → 发布。
- Forge/NeoForge：哈希检查/无哈希确认 → installer 归档 → installer 子进程 → 版本 staging
  → 短时共享库写事务 → 校验 → 发布。
- OptiFine：无哈希确认 → 官方 installer（工具 Java 17+）→ 独立安装从生成的版本配置构造自定义
  Profile 并把本地补丁库绑定到 `optifine-standalone/`，Forge 组合使用 `optifine-forge/` 并在
  Forge 安装后合并清单；历史 `optifine/` 路径保持不变 → 校验 → 共享库提交后发布版本目录。
- Modpack：隐藏 staging → loader 库暂存 → overrides/文件 → materialize → 校验 →
  `.caml-modpack.json` → 发布。

所有安装写操作通过 `InstallationCoordinator`：按实例 ID 排序获取实例锁，再获取共享库写事务。
下载、外部 installer 和 Modpack 内容操作不长期持有共享库写锁；`materialize()` 只做本地库合并
和持久化。共享库写事务使用 journal/备份，journal、committed 标记和库文件替换执行 `force`；
目录 fsync 在平台支持时执行，否则 best-effort。新实例先 staging，实例扫描忽略
`.caml-version-install-*` 与 `.caml-modpack-stage-*`。staging 创建时同步写入 `.caml-install`
恢复记录，后端启动时按已知游戏目录恢复：保留已发布目标，删除未发布 staging；已提交共享库作为
additive 缓存保留。版本 staging 必须直接位于 `versions/` 下且不能指向目标实例目录；
实例路径与版本继承链分别由 `InstanceLayout`、`VersionInheritanceResolver` 统一解析。
发布顺序仍是先库后版本，不宣称跨资源绝对原子。

### 7.3 启动与退出

```text
BackendLaunch
  → VersionInstaller 补全版本
  → JavaVersionAdvisor / JavaLocator
  → GameDataLayout（FULL/NONE，整合包强制 FULL）
  → LaunchPlanner
  → VirtualAssetInstaller / NativeExtractor
  → ClasspathBuilder / 参数构建 / 占位符替换
  → ProcessLauncher → GameProcess
      → GameExitClassifier + CrashAnalyzer → GameExitEnricher → GameExit
```

`GameProcess` 用 `GameOutputSignals` 流式累计整段输出的退出分类和崩溃信号，不保留全部日志
文本；`GameExitClassifier` 与 `CrashAnalyzer` 共用 `GameOutputRules` 的标记规则。
`stop()` 先终止后代进程，`destroy()` 后等待 3 秒，超时强制终止。`GameLaunch` 只公开
`sessionId`、实例、Java、classpath 和进程句柄。

启动准备在版本安装完成后持有共享库读租约，classpath、natives 和进程启动不会与共享库写事务
交错。`GameLaunch` 携带 `sessionId`，后端的 `GameSessionManager` 原子认领并维护多实例会话：
不同实例可以并行，同一实例的重复启动在直接 API 入口同样被拒绝，旧会话事件不能覆盖新会话状态。
会话投影包含 STARTING、LAUNCHING、RUNNING 以及 FAILED、CANCELLED、EXITED 终态。
启动会话在建立时绑定一个 `DownloadTaskSnapshot`，Java 预检、警告后继续与实际启动复用同一
快照；新会话重新捕获当前策略。
`GameLaunchService.stopSession` 终止运行中会话的进程并进入 EXITED，`cancelSession` 委托同一入口。

退出后 `GameExitEnricher` 按启动时间读取实际 `gameDataDirectory` 下的游戏日志、
`crash-reports` 和 `hs_err_pid`；常见 Windows 原生异常码和 Unix 信号码映射为崩溃。
`GameExitNotice` 携带该实际数据目录，前端不再按当前隔离设置重新解析。

### 7.4 账号

- 离线账号使用 `UUID.nameUUIDFromBytes("OfflinePlayer:" + username)`。
- Microsoft 使用设备码 OAuth → Xbox Live → XSTS → Minecraft Services。
- Yggdrasil 支持 authenticate/refresh/validate、多角色、authlib-injector。
- accessToken/refreshToken 与账号级 clientToken 加密保存；密码不落盘。
- UUID/profile id 统一走 `UuidCodec`，认证错误码统一走 `AuthError`，认证 HTTP 统一走
  `AuthHttpClient`；账号凭据可用性由 `AccountStatus` 统一表达。
- 同一账号 refresh 按账号串行并用版本号合并并发解析，写回前重读最新账号；Yggdrasil refresh
  响应缺少 `availableProfiles` 时保留已知角色。
- 实例账号优先，其次全局默认账号。

### 7.5 内容

- `ModService` 聚合 Modrinth 与 CurseForge，支持 MOD、MODPACK、SHADER、RESOURCE_PACK、WORLD。
- Modrinth 与 CurseForge 实现统一 `ModSourceClient`；多来源搜索按下载量降序并以
  `ModSearchCursor` 记录各来源已消费条数，前端分页传递游标，缺少游标时按页索引回退。
- 项目详情缓存由 `CachingModSourceClient` 统一提供 5 分钟 TTL、64 项 LRU，并按项目 id/slug
  建立别名键；Modrinth 与 CurseForge 共用。
- `DownloadIntegrity` 统一内容 SHA-1/MD5 约束与 MD5 回退；地图和整合包归档缺少哈希时拒绝写入。
  所有内容下载复用 `DownloadItem`/`FileDownloader`/`DownloadExecutor`，临时文件经
  `AtomicFiles` 原子替换；地图与整合包目录通过 `AtomicFiles.createOnly`/`VersionDirectoryStage`
  发布。
- `SafeArchiveExtractor` 统一 ZIP 解压的路径边界、重复条目、条目数/体积限制与取消检查；
  `ResolvedModpackFile` 统一 Modrinth/CurseForge 整合包文件解析和下载；`ModUpdateResolver`
  统一本地 Mod 更新检查。
- `ModDownloadResult` 区分 `DownloadedFile`（直接下载文件）与 `InstalledContent`
  （地图世界目录或整合包实例目录）；`downloadTo` 返回 `DownloadedFile`。
- 地图仅 CurseForge，下载 ZIP 后解压到实例 `saves/<世界名>`。
- Modrinth 依赖名批量查询；CurseForge 文件列表大分页、依赖名批量查询。
- Mod 启停与更新由目录级状态、文件事务和失败回滚共同管理，详见下文“目录级 Mod 状态身份”“状态读取优先级”
  与“启停与更新事务边界”。

#### 受管 Mod 更新链路

管理页单个 Mod 更新的正式链路是：

```text
ManageInstancesView
  → HomeViewModel.startModUpdate
  → DownloadsViewModel.startModUpdate
  → ContentDownloadViewModel.startModUpdate
  → DownloadTaskRunner.startManaged
  → FrontendServices.startManagedDownload
  → createManagedDownload
  → new ManagedDownload
  → bindCancelAction
  → tasks.register
  → submitManagedDownload
  → downloadExecutor
  → ManagedDownload.runWork
  → BackendInstances.updateInstanceMod（显式重载）
  → ModUpdateTransaction
```

- 页面每次扫描并应用详情时，以 `resolveInstallTarget(details)` 冻结规范化绝对游戏目录、实例 ID 与隔离
  模式为 `ContentInstallTarget`；点击更新时由 `buildUpdateRequest` 构造不可变 `ModUpdateRequest`，同时
  保存当前基础文件名与显式 `ModFile`。`ContentInstallTarget` 不持有 JavaFX 属性，也不会在后台重新读取
  `LaunchSettings`。
- `ContentDownloadViewModel` 以 `ModUpdateKey(ContentInstallTarget, currentFileName)` 维护活动任务与提交
  去重：同键的非终态任务直接复用，终态任务先清理；提交期间使用 `submittingModUpdates` 防止重复登记。
  这是前端活动操作身份，不是后端文件资源锁。
- `DownloadTaskRunner.startManaged` 创建受管 `DownloadTask` 和令牌后调用
  `FrontendServices.startManagedDownload`；后者创建 `ManagedDownload`、绑定取消动作、先登记任务列表，再经
  `DownloadChannel.submit` 锁内加入唯一活动集合，锁外提交到共享单线程 `downloadExecutor`。worker 内的
  `ManagedDownload.runWork` 通过 `DownloadChannel.tryStart` / `Control.tryStart()` 进入 `RUNNING`，并把
  `DownloadTask.createManaged` 创建的执行令牌交给后端工作体。
- 当前指定 `ModFile` 下载地址与校验值的 Mod 更新由 `ModService.downloadTo` 直接使用显式文件元数据，
  不捕获 `DownloadTaskSnapshot`，也不在后台重新读取下载策略或来源设置。
- `ManageInstancesView.dispose()` 只移除页面监听、关闭页面作用域并清理页面行与图标任务，不调用
  `DownloadTask.cancel()`；真实受管更新继续运行。页面重建后通过
  `HomeViewModel.activeModUpdate(target, currentFileName)` 找回活动任务并恢复观察。
- 任务进入 `SUCCEEDED` 时，`ContentDownloadViewModel` 从活动映射移除任务并按目标递增
  `modUpdateGeneration`；`ManageInstancesView` 在扫描和刷新前比较代次，发现更新已完成则重新加载，
  避免旧扫描结果覆盖更新后的状态。应用关闭时 `MainViewModel` 先移除 Mod 观察，再由
  `FrontendServices.shutdown()` 关闭下载通道并取消活动受管任务。

#### 兼容下载与更新入口

- `InstanceContentViewModel.updateInstanceMod` 与 `HomeViewModel.updateInstanceMod` 仍然存在，返回
  `AsyncTaskHandle<ModDownloadResult>`，经 `FrontendServices.runDownload` 进入共享
  `downloadExecutor`。该兼容链路调用 `BackendInstances.updateInstanceMod` 旧重载；调用方不提供取消令牌，
  后端在获取实例锁后读取严格隔离设置并新建 `DownloadCancellationToken`。
- `DownloadsViewModel.downloadMod`、`downloadContent`、`installModpack` 仍保留，分别转发到
  `ContentDownloadViewModel` 的对应旧入口。它们入口处捕获 `DownloadTaskSnapshot`，通过
  `runDownload` 返回 `AsyncTaskHandle`，不产生受管六态任务；普通内容下载、整合包安装和旧 Mod 更新
  均共用同一条单线程下载队列。
- 正式管理页的 Mod 更新使用 `startModUpdate` 受管路径，不使用上述旧入口。旧入口的收拢与清理属于
  CAMLdebt A04/A05/A06 的已完成审计范围；`DownloadTaskRunner.start` 与 `Start` 已删除，
  `LegacyDownloadRun`/`attachFuture`/`futureCancelRequested` 已删除，但 `AsyncTaskHandle` 公共兼容路径仍保留，
  不与受管六态任务合并；`ArchitectureBoundaryTest` 在 `FrontendServices`、`DownloadChannel`、
  `LegacyDownloadAdapter` 及其嵌套类型范围内断言上述旧内部机制不得恢复，同时允许无关类型使用同名成员。

#### 目录级 Mod 状态身份

- 新的显式状态键由规范化绝对 `modsDirectory` 与不含禁用后缀的基础文件名 `baseFileName` 共同组成，
  由 `ModStateKey`、`ModStateSnapshot` 和 `ModStateSettingsRepository` 共同维护。它不是旧的
  `instanceKey`；`instanceKey` 继续只服务 `disabledMods` 历史兼容和账号绑定键。
- NONE 的实际 Mod 目录是 `<game>/mods`；FULL 是 `<game>/versions/<instance>/mods`。实例版本目录存在
  `.caml-modpack.json` 时，`GameDataLayout.effectiveIsolation` 强制使用 FULL，即使调用方传入 NONE。
- 两个 NONE 实例共享游戏根目录下同一个真实 `mods` 目录，因此共享该目录的显式状态和物理文件；两个
  FULL 实例各自使用独立目录身份；同一实例在 NONE/FULL 间切换时，两个目录的显式状态互不覆盖。
- `toAbsolutePath().normalize()` 只是词法规范化，不等同于真实文件系统物理身份解析；R7 的
  `ModDirectoryLock` 以该规范化路径作为同 JVM 内共享 Mod 写入互斥键，但不消除符号链接、挂载点、大小写
  别名或外部进程替换竞争。

#### 状态读取优先级

正式扫描通过 `SettingsService.configuredDisabledModsForDirectory` 组装目录级有效禁用集合，顺序如下：

1. 读取旧 `disabledMods` 中当前 `instanceKey` 对应的记录；
2. 扣除 `modStateMigrationHistory.processed` 中属于同一旧实例键的已处理项；
3. 叠加当前规范化 `modsDirectory` 在 `modStateSnapshot` 中的显式状态：`DISABLED` 加入，`ENABLED` 移除；
4. 磁盘扫描再以物理 `.disabled` 后缀（忽略大小写）决定最终禁用状态，即
   `物理后缀 OR 配置层禁用`。

更新使用上述有效禁用集合与物理 `.disabled` 后缀共同确定更新后的禁用状态；启停不调用
`configuredDisabledModsForDirectory`，而由调用方明确传入目标禁用值，`ModToggleTransaction` 检查实际文件
候选、按需移动文件，最终通过 `setModDisabledForDirectory` 提交显式状态。

缺少状态键与存在显式 `ENABLED` 键不同：显式 `ENABLED` 会覆盖旧配置层禁用记录，但不会自动移除物理
`.disabled` 后缀。异名更新会通过 `replaceModStateForDirectory` 删除旧基础文件名的显式键并写入新基础文件
名的最终状态；未处理旧记录在旧键移除后仍可能重新参与兼容读取，已处理历史记录不会重新参与。当前没有
自动迁移旧 `disabledMods` 的正式触发链路，不能把旧记录描述为已自动迁移。目录级状态读取使用严格配置
解析，损坏或不支持的旧记录、快照或历史会被拒绝；旧 `disabledMods` 普通读取入口保留其既有兼容语义。

#### 启停与更新事务边界

- `ModToggleTransaction` 要求当前线程已持有实例锁，解析实际 `modsDirectory`。它要求唯一文件候选，
  拒绝符号链接、非普通文件、目标已存在和匹配但无法无损往返的文件名；源与目标状态一致时只提交目录级
  配置。需要移动时先捕获源文件身份（`fileKey`、大小、SHA-256，缺少 `fileKey` 时使用硬链接身份凭据，
  无法建立凭据则保守拒绝），用 `AtomicFiles.createOnly` 移动并确认身份，再调用
  `setModDisabledForDirectory` 提交配置。配置或移动失败时按所有权检查回滚；回滚不完整或身份无法确认时
  保留身份凭据和恢复资料，不执行无条件删除。`ModDirectoryLock` 在外层实例锁内覆盖候选解析、无移动
  配置提交、物理移动与失败回滚；`SettingsStore.writeLock` 位于最内层。
- `ModUpdateTransaction` 在下载前检查唯一源文件、目标冲突、目标路径与取消令牌，并通过
  `findRelatedModEntries` 对匹配候选执行文件名无损往返校验；无关的异常文件名不会阻止不相关的合法更新。
  下载在 `mods` 下的 `.caml-mod-update-*` staging 目录执行，下载层沿用既有 SHA-1/MD5 完整性校验。
  下载后复核源文件路径、大小、禁用状态、SHA-256 与 `fileKey`，备份旧源并校验备份摘要，发布前再次复核
  源和目标。同路径替换使用 `AtomicFiles.replace`，异名更新使用 `AtomicFiles.createOnly` 后删除旧源，
  随后通过 `replaceModStateForDirectory` 提交目录级状态。预检在目录锁内完成，随后释放目录锁执行下载；
  下载结束后重新获取目录锁，重读有效禁用状态并复核源、目标、身份和取消令牌，再在锁内发布与回滚。
- 更新发布或配置提交失败时，回滚只处理能够确认所有权的已发布目标和旧源；配置提交失败时先设置
  `cleanupStaging=false`，回滚不完整则保留 staging 和恢复资料供人工恢复。提交前存在取消检查边界，进入
  发布与配置提交段后不再因取消请求回滚已提交结果。文件与配置更新是尽力原子与事务式回滚，不是支持
  断电恢复的数据库式原子事务。

#### 资源并发边界

- 业务任务身份：`ContentInstallTarget` 冻结规范化绝对 `gameDirectory`、`instanceId` 与隔离模式；
  `ModUpdateKey` 为 `(ContentInstallTarget, currentFileName)`。它们只用于前端活动任务去重、提交防重入
  和页面重建后的观察恢复，不是后端文件资源锁。
- 实例安装身份：`InstanceInstallLock` 按规范化 `gameDirectory + instanceId` 协调同实例写入，支持同线程
  重入并以实例锁文件协调；两个 NONE 实例即使共享同一 `mods` 目录也持有不同实例锁。该锁当前不感知
  下载取消令牌，`token.cancel()` 不能唤醒正在等待实例锁的线程，物理线程中断可以。
- 共享 Mod 写入资源身份：`ModDirectoryLock` 以规范化绝对 `modsDirectory` 为键，在同一 JVM 内跨
  Backend 共享；注册表使用引用计数回收，支持同线程重入、超时、物理中断和取消令牌感知等待。Mod 启停、
  Mod 更新、普通 MOD 下载和 OptiFine NONE 共享发布四条正式写入链路都使用该锁；下载网络阶段释放，
  提交阶段重新获取并复核；OptiFine FULL、Standalone、Legacy Forge 与 noop 路径不获取根 `mods` 锁。
- 持久化状态身份：`ModStateKey` 为规范化绝对 `modsDirectory` 与基础文件名的组合，标识配置条目；它不是
  资源锁，目录锁不能替代独立配置写入互斥。
- 锁顺序固定为 `InstanceInstallLock` → `ModDirectoryLock` → `SharedLibraryTransaction` 写锁 →
  `PendingOptiFineMod` 条纹锁；`SettingsStore.writeLock` 是最内层。已持有共享库写锁的 OptiFine 共享
  发布快速拒绝反向获取目录锁，条纹锁只在目录锁内协调目标状态。
- `ModUpdateKey` 和单线程 `downloadExecutor` 只串行化前端当前进程的下载工作，不能替代后端目录锁；
  独立 `settingsExecutor` 与下载执行器仍可能产生更新/启停竞争，最终由 `ModDirectoryLock` 串行化。
  独立 `SettingsService` 实例不共享 `SettingsStore.writeLock`；正常单 Backend 由 `SingleInstanceLock`
  限制同一 data directory 的第二实例。该锁不提供跨进程、完整符号链接/挂载点/大小写别名解析或强一致
  读快照；外部进程仍可在复核与系统调用之间替换文件。

### 7.6 设置、主题、语言、日志

- 设置写入由写锁串行化，使用临时文件 + 移动。只有 `settings.properties` 内容无法解析
  （`IllegalArgumentException`）时才隔离为 `.corrupt-*` 并回退默认值；读取失败（占用、权限、
  路径不可用）直接上抛 `IOException`，绝不隔离或覆盖原文件，也不复用解析到一半的键值。
- 单个 `update()` 与 `compute()` 已在写锁内完成读取-修改-写入；`clientToken()` 通过
  `compute()` 原子生成并落盘，`gameLocations()` 的读取合并后写回仍需补强。
- 主题来自 `<data>/themes/*.css`，后端只持久化 ID，前端加载 CSS；默认 `night`。
- 11 种内置语言由生成器产出；新增语言需要登记生成器列表、`BUNDLED_LOCALES`、
  后端名称表和测试列表。
- `LatestLogService` 异步写 `latest.log`，失败/显式标记时归档 `.log.gz`。

## 8. 前端架构

`CAMLApplication` 负责后端初始化、主题/语言、窗口几何、场景根切换和关闭清理。
应用级 `MainViewModel` 在语言重建期间复用，持有 `LaunchSettings`、主页/下载/设置/账号/实例
子 ViewModel、当前 `AppPage`、未关闭的崩溃通知和 installer 确认请求。`MainView` 只监听这些属性，
切换页面、显示遮罩和重建绑定；不再使用 `snapshot/restore` 复制业务状态。

View 负责 JavaFX 控件、布局、焦点和 `PageLifecycle`；页面交互调用 ViewModel 命令。ViewModel
使用 JavaFX property/observable list 和 `Platform.runLater`，但不得依赖 `javafx.scene`、`Stage`
或 `view` 包。`FrontendServices` 是 Model/服务层入口，集中后端 facade、线程池、日志 Sink 和错误转换。
`ArchitectureBoundaryTest` 固化 View 不依赖旧 controller/model 服务、ViewModel 不反向依赖 View
或 Scene/Stage 的边界。

主页启动校验、会话投影、Java 警告和 Xrandr 提示在 `HomeViewModel`；实例位置与二级路由在
`InstancesViewModel`；下载/安装编排、内容分页和任务选择在 `DownloadsViewModel` 及相关内容
ViewModel；设置持久化、Java 选择和账号登录状态分别在 `SettingsViewModel`、`AccountViewModel`。
`GameDirectoryViewModel` 为共享状态扫描记录请求代次、规范化目录、绑定设置与选择快照，迟到的
旧结果或失败不会覆盖当前目录、手动选择或安装后选择；旧列表缺少新实例时保留选择并触发一次
最新扫描。普通版本与整合包安装成功经 `DownloadsViewModel` → `MainViewModel` → `HomeViewModel`
通知；`GameDirectoryViewModel` 按实际安装目录匹配当前目录后失效旧扫描代次与目录缓存并异步
重扫，保留已选新实例。一次逻辑扫描最多自动补扫一次，返回给调用方的句柄覆盖整次逻辑操作，可
取消补扫，并在完成、失败、拒绝或取消后进入明确终态。

`GameSessionManager` 仍是后端多会话权威；前端只消费其投影。`LaunchSettings` 只保留一个实例，
不再通过 `copy()` 让安装回调捕获旧副本。`PageLifecycle` 提供 `onShow`/`onHide`/`dispose`；
持久 ViewModel 上的监听器通过页面作用域或显式 remove 释放，`AsyncTaskHandle` 的完整页面作用域
仍属于后续增强。

受管下载在前端由 `DownloadTask`、`DownloadTaskRunner`、`ManagedDownload`、`DownloadChannel`、
`LegacyDownloadAdapter`、`ContentInstallTarget` 和 `DownloadTaskPresentation` 承担：`ModDetailView` 以文件与不可变安装目标组成的内容操作键关联同一
文件在不同分组/筛选重建后的全部按钮，在 `QUEUED`、`RUNNING`、`CANCELLING` 期间同步禁用，目标变化后
重新计算，任务终态仅按自身任务身份移除操作；`dispose()` 只释放页面监听和操作记录，不取消真实任务。
`TasksView` 与 `DownloadProgressView` 只读取快照并调用 `cancel()`，`onHide`/`dispose` 停止刷新时间线，
隐藏后恢复或重建页面从同一快照得到一致进度和阶段标记。

`view/` 按 `common`、`home`、`download`、`content`、`instance`、`settings`、`tasks` 分包。
`viewmodel/` 根包保留 `MainViewModel`、`LaunchSettings`、`AppPage` 和
`InstallerApprovalRequest`，其余按 `home`、`download`、`content`、`settings`、`account`、
`instance`、`tasks` 分包；`model/FrontendServices` 提供下载、目录扫描、设置、检查、元数据、图标、
Java、启动线程池，并在 `Platform.runLater` 回 UI。

`FrontendCrash` 安装为 JVM 默认未捕获异常处理器：按"异常类 + 消息"去重、每次会话最多弹
3 个窗口、忽略取消/中断，并写一条 `[FATAL]` 日志让 `LatestLogService` 归档本次日志。
`CAMLApplication.init()` 与 `start()` 另外显式捕获启动期失败：这两处抛出的异常不会经过默认
处理器，`LauncherImpl` 会直接 `tkExit`，打包成 GUI 应用时表现就是"闪一下就没"。`init()`
阶段还没有任何 `Stage`，因此 `CrashWindow` 是独立 `Stage`，只用内联样式和原生 JavaFX 控件，
不依赖主题、CSS 或 `MainView`；文案经 `CrashText` 取值，语言表未就绪时退回内置中英文。
`init()` 中弹窗后必须阻塞到窗口关闭（有 300 秒上限兜底），否则事件循环还没起来就会退出。

## 9. 线程模型

- 网络、磁盘、认证、安装、进程和更新检查在后台执行器运行。
- 前端通过 `AsyncTaskHandle` 取消任务；后端阻塞 API 接受下载/取消令牌。
- UI 更新统一 `Platform.runLater`。
- `FrontendServices.downloadExecutor` 是唯一的下载单线程池：受管下载任务、原版/loader/Modpack 安装、
  内容下载和旧 `runDownload` 的 Mod 更新都经 `DownloadChannel` 的单一 `Entry` 活动集合与唯一
  `executor.execute(entry.futureTask())` 串行执行，不存在第二个下载执行池或任务队列；`DownloadChannel`、
  `DownloadTaskRunner`、`ManagedDownload` 和 `LegacyDownloadAdapter` 不创建线程。后端实例锁和共享库读写租约
  并不表示这些前端入口可以并行。`launchExecutor` 使用 cached pool，启动准备可以并行。
- 目录扫描使用独立单线程 `directoryScanExecutor`（`TaskLane.DIRECTORY_SCAN`），不占用下载
  队列；下载/安装/内容更新仍保持单线程串行语义，扫描结果仍经 `Platform.runLater` 回到 UI。
  `FrontendServices` 追踪目录扫描句柄，正常完成后移除，`shutdown()` 同时取消运行中与排队扫描；
  取消后的扫描不会产生成功或失败 UI 回调。
- 目录扫描由 `GameDirectoryViewModel.ScanOperation` 统一管理逻辑生命周期：首次扫描与自动补扫
  共享同一个逻辑句柄，每个逻辑请求最多补扫一次；`HomeViewModel.dispose()` 先释放
  `GameDirectoryViewModel`，使代次失效并取消当前逻辑及物理扫描，释放后拒绝新的共享扫描且迟到
  FX 回调不修改状态或实例选择。成功、失败和公共通知回调抛出异常时仍会收口逻辑句柄并保持原异常
  传播，清理 `activeScan` 时只处理仍属于该操作的活动引用。扫描结果发布期间，在写入
  `gameDirectoryInfo`、修改实例选择、执行公共通知和成功回调之后会通过 `canPublish()` 重新检查
  释放状态、活动操作归属、代次与目录有效性，避免 JavaFX 属性监听器同步重入后旧扫描继续发布状态。
- 兼容 `runDownload` / `TaskLane.DOWNLOAD` 经 `LegacyDownloadAdapter` 保留 `AsyncTaskHandle` 逻辑句柄和唯一
  `FutureTask`；`DownloadTaskRunner.start` 与 `Start` 已删除。受管任务由 `ManagedDownload` 绑定
  `DownloadCancellationToken` 与 `FutureTask`，工作体退出后才终结。其他长任务主要依赖线程中断，不响应中断的
  操作可能继续执行。
- 受管下载的终态回调只在 FX 线程交付：工作线程先提交终态并移出活动集合，再通过 `Platform.runLater`
  派发监听和业务回调；`FrontendServices.shutdown()` 与 `MainViewModel.shutdown()` 先拒绝新提交、取消
  排队/运行任务并关闭下载通道，关闭后的迟到 FX 回调不会写 UI。`ArchitectureBoundaryTest` 固化的范围是：
  `DownloadTaskState`、`DownloadTaskTransitions`、`DownloadTaskLifecycle` 不依赖 View、ViewModel、
  FrontendServices、JavaFX、网络、文件系统、文本服务、后端设置服务或 `DownloadPolicyStore`；View
  不得通过普通调用、方法引用或 `DownloadTask.Control` 访问写任务状态/遥测，也不得调用精确 owner
  `DownloadListener` 的接口写入/通知方法，不得构造 `DownloadTask` 或调用 `createManaged`；View 不依赖包内
  `DownloadTaskRunner`；`ArchitectureBoundaryTest` 精确检查 `FrontendServices.downloadExecutor` 与
  `DownloadChannel.executor` 的字段访问来源，禁止其他方法读取/改写或转交这两个字段，并断言
  `DownloadChannel` 仅在 `submit` 中调用一次 `ExecutorService.execute`、不使用 `executor.submit` 二次包装、
  不自行创建执行器。非下载执行器（如 `checkExecutor`、`metadataExecutor`、`directoryScanExecutor`）不受该
  下载专属规则限制；`DownloadChannel`/`LegacyDownloadAdapter` 也不依赖 JavaFX Scene 或 View，受管/旧实现
  不创建执行器。`FrontendServices$LegacyDownloadRun` 必须不存在，下载相关实现不得恢复 `attachFuture` 或
  `futureCancelRequested`，不全局禁止无关类型同名成员。
  静态规则的能力边界是当前两个受保护字段的直接字段访问来源与 `DownloadChannel` 内显式调用点；它不做全程序
  别名或任意间接数据流分析，也不能自动证明所有执行器实例归属。FIFO、单线程峰值、取消中断次数和关闭快照
  时间线继续由注入执行器、`DownloadChannelContractTest`、`LegacyDownloadChannelTest` 与受管执行测试验证。
  `DownloadTaskPresentation` 的无状态性质和 `ContentInstallTarget` 的不可变/无服务依赖仍无专门 ArchUnit
  规则完整验证。
- 已知例外/缺口：启动成功设置写入使用设置线程；
  账号设置页仍有一处 FX 线程读取 `servers.json`，应在后续修复。

## 10. 安全边界

- 密码不持久化；refresh token 加密；`AuthSession`、`LaunchPlan`、`LaunchCommand`、
  `GameLaunch` 的 `toString()` 已脱敏。
- 启动命令使用 `List<String>`；未知占位符在启动前失败。
- `SafePaths` 做词法边界检查，但仍不能阻止已有符号链接逃逸。
- 无哈希外部 installer 在写盘前经过 `InstallerApprovalService`，默认拒绝；前端确认后才执行。
- 发布包不包含游戏资源；许可证和 JDK 法律文件由打包任务 staging。

## 11. 测试

- 274 个测试套件、3260 项测试，3193 passed / 0 failure / 0 error / 67 skipped（CAMLBackend 2596、
  CAMLFront 659、CAMLLanguage 4、CAMLUI 1；67 项跳过为既有 `fileKey`/大小写不敏感路径平台假设）。
- JaCoCo 行覆盖需在 MVVM 重构后重新统计；旧覆盖率不再作为当前基线。
- 网络测试使用本地 HTTP 服务；进程测试使用假 Java 主类；前端 ArchUnit 固化模块边界。
- 覆盖缺口见 [roadmap.md](roadmap.md) 与 `TODO.md`。
