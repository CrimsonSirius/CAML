# CAML 总体架构

> 本文按当前代码重写，最后核对时间：2026-12-02；基线提交：`f30ceba`。
> 涉及“已实现/未实现”的表述以仓库代码和测试为准，不以历史计划为准。

## 1. 目标与硬边界

CAML 是 Java 25 + JavaFX 的 Minecraft 启动器，架构目标是把协议、下载、安装、认证、Java 运行时和进程启动集中在纯 Java 后端，把界面、状态绑定和用户交互留在前端。

硬边界如下：

- `CAMLBackend` 是纯 Java，不 import JavaFX，不依赖 `CAMLFront`。
- `CAMLFront` 只负责 JavaFX 页面、交互和状态绑定，不直接读写文件、不直接发 HTTP、不直接启动进程。
- `CAMLUI` 只包含 JavaFX 控件、布局和结构 CSS，不依赖后端业务模块。
- `CAMLLanguage` 只包含语言契约、生成器工具和语言 JSON，不在运行时读取文件、检测语言、执行回退或格式化文本。
- 前后端通过 `CAMLBackend` 及其领域 facade、DTO、`CompletableFuture`、下载/进程监听器和语言事件交互。
- 游戏安装与启动不得依赖第三方 Minecraft 启动库，元数据和启动逻辑按公开协议自行实现。

## 2. 模块与依赖

```text
CAMLFront ──> CAMLBackend ──> CAMLLanguage
    │              │
    └──────────────┴──────> CAMLUI
```

| 模块 | 职责 | 主要依赖 |
|---|---|---|
| `CAMLLanguage` | 语言标识、语言文本契约、生成期翻译工具、11 套内置 JSON | Gson |
| `CAMLBackend` | 组合服务、生命周期、状态；按领域暴露 facade | CAMLLanguage、Gson、Log4j API、TwelveMonkeys WebP |
| `CAMLUI` | JavaFX 控件库、页面宿主、缩放工具、结构样式 | JavaFX Controls |
| `CAMLFront` | JavaFX 应用入口、页面、控制器、异步任务、进程日志展示 | CAMLBackend、CAMLUI、CAMLLanguage、JavaFX |

根工程统一使用 Java toolchain 25、UTF-8 编译、JUnit Platform；构建版本为 `1.0-SNAPSHOT`。

## 3. 后端包结构

| 包 | 职责 |
|---|---|
| `api` | `CAMLBackend` 组合根、六个领域 facade、`BackendStatus` |
| `auth` | 离线、微软、Yggdrasil、authlib-injector、账号存储和实例账号解析 |
| `config` | `BackendConfig`、默认数据/游戏目录和启动目录创建 |
| `download` | 下载模型、监听器、重试入口、单流/分片下载、续传状态、并发执行和下载源 |
| `download.plan` | 版本文件与资源对象下载计划 |
| `error` | 稳定错误码 `BackendError` 和结构化异常 |
| `instance` | 实例名规则、版本安装、继承解析、FULL/NONE 隔离、实例检查、图标/元数据 |
| `io` | 路径越界防护 `SafePaths` |
| `json` | Gson 文件读写 |
| `language` | 语言初始化、发现、目录加载、回退、格式化与事件发布 |
| `launch` | 启动计划、classpath、参数、natives、进程、兼容修复与预检 |
| `loader` | Fabric/Quilt/Forge/NeoForge/OptiFine 版本查询和安装 |
| `log` | UI 日志 `latest.log`、失败归档 |
| `metadata` | 版本清单、版本 JSON、规则、继承合并 |
| `mod` | Modrinth/CurseForge 搜索、详情、依赖展示、下载和图标 |
| `modpack` | Modrinth `.mrpack` 与 CurseForge `manifest.json` 整合包安装（staging + 原子发布） |
| `runtime` | 游戏 Java 检测、要求匹配、托管仓库和 Foojay 下载 |
| `settings` | `settings.properties` 持久化 |
| `system` | 系统/设备/内存/依赖信息和目录打开 |
| `theme` | 外部 CSS 主题扫描、默认主题复制和选择持久化 |

## 4. 后端生命周期

`CAMLApplication.init()` 创建 `CAMLBackend(BackendConfig.defaults())` 并调用 `start()`。

`CAMLBackend.start()` 的固定顺序：

1. `BackendPaths.ensure()` 创建数据目录、`logs`、`cache`、`themes`、`java`、游戏目录和 `versions`。
2. `SingleInstanceLock.tryAcquire()` 获取启动器单实例锁。
3. `BackendSettings.ensureThemes()` 复制缺失的内置主题；旧版 `mango.css` 自动迁移为 `coffee.css`，不覆盖已有文件。
4. `LatestLogService.start()` 截断并打开 `logs/latest.log`。
5. `BackendSettings.initializeLanguage()` 同步内置语言、读取语言设置并建立语言快照。
6. 读取自动游戏语言。
7. `BackendDownloads.initialize()` 读取下载并发、解压限制和下载源，并应用到安装器与 HTTP 客户端。
8. `BackendJava.initialize()` 应用 Java 选择；`BackendAccounts.initialize()` 应用 authlib-injector 覆盖路径。
9. 标记 backend ready。

`CAMLBackend` 只保留组合和生命周期，领域调用通过 `settings()`、`java()`、
`accounts()`、`downloads()`、`instances()`、`launch()` 进入对应 facade。

#### 4.1 组合根装配（Core + 域工厂）

构造器不再顺序 `new` 全部服务，而是拆成“共享记录 + 域工厂”，避免手写装配过长导致
“看起来接上了、其实没接”的重复实例：

- `createCore(config)` → `Core`：`JsonService`、`MetadataService`、`JavaLocator`、
  `FileDownloader`、`SettingsService`、`LanguageService`、`ThemeService`、内存/系统/设备信息。
  这些是**全程共享的单例**，重复构造会出错（例如 `FileDownloader` 双实例会带来双份线程池）。
- `createDownloadCore(config, core)` → `DownloadCore`：版本清单、下载计划、`ModService`、
  图标、托管 Java 与 `VersionInstaller`。
- `createLoaders(config, core, downloadCore)` → `LoaderStack`：Fabric/Quilt/Forge/NeoForge/
  OptiFine 服务与安装器、`ExternalLoaderInstaller`、`ModpackInstaller`。
- `createLaunchStack(config, core, downloadCore)` → `LaunchStack`：兼容修复、启动计划、
  `GameLaunchService`。
- `createAccounts(config, core)` → `AccountStack`：`AccountService` 与 `AuthlibInjectorService`。

域工厂只接收上游记录作为参数，从编译期约束“共享单例只能来自上游”，防止重复实例化。
构造器本身只负责按顺序调用这些工厂并组装六个 facade。

原先 `createLaunchStack` 里还构造了 `JvmArgumentsBuilder`、`GameArgumentsBuilder`、
`LaunchCommandBuilder` 三个从未使用的局部变量（`ProcessLauncher` 内部会自建
`LaunchCommandBuilder`）。它们已在独立改动中删除，组合根不再保留死代码。

#### 4.2 依赖可见性与可执行约束

- `CAMLBackend` 使用 `java-library` 插件，并把 `CAMLLanguage` 声明为 `api` 依赖：
  `BackendSettings` 的公开签名直接返回 `LanguageSelectionMode`、`LanguageFallbackMode`
  和 `LanguageService`（实现 `LanguageTextProvider`），必须是 `api` 才能进入消费者的
  编译类路径。
- 第 1 节的硬边界由 `CAMLFront` 的 `ArchitectureBoundaryTest`（ArchUnit）逐条断言：
  后端不引用 `javafx.*`、不反向依赖 `front`/`ui`；`CAMLUI` 只依赖 JavaFX；
  `CAMLLanguage` 不依赖其它模块；`CAMLFront` 不直接使用 `ProcessBuilder`。
  测试放在 `CAMLFront`，因为它是唯一同时看到四个模块字节码的位置。

## 5. 数据目录

默认 `BackendConfig`：

- 数据目录：`~/.caml`
- 游戏目录：`~/.minecraft`
- 两者在 Windows/Linux 都以用户主目录为基准，避免安装目录只读问题。

| 路径 | 内容 |
|---|---|
| `~/.caml/settings.properties` | 游戏位置、隔离、内存、JVM 参数、下载、Java、语言、窗口、账号绑定、禁用 Mod 等；损坏文件会改名为 `settings.properties.corrupt-*` 后从默认值恢复 |
| `~/.caml/theme.txt` | 当前主题 ID |
| `~/.caml/themes/*.css` | 外部主题；内置 `coffee.css` / `night.css` 首次启动复制 |
| `~/.caml/lang/*.json` | 运行时语言文件；内置语言随启动器版本同步 |
| `~/.caml/logs/latest.log` | 本次 UI 日志；有失败时退出额外生成 `.log.gz` 归档 |
| `~/.caml/cache/version_manifest_v2.json` | 版本清单缓存 |
| `~/.caml/cache/mod-icons/` | Mod/光影/资源包图标缓存（WebP 转 PNG） |
| `~/.caml/java/<platform>/<name>/` | CAML 托管 Java |
| `~/.caml/accounts/accounts.json` | 账号索引，token 字段加密 |
| `~/.caml/accounts/secret.key` | 本机账号加密密钥 |
| `~/.caml/accounts/servers.json` | Yggdrasil metadata 磁盘缓存 |
| `~/.caml/authlib-injector/1.2.5/` | authlib-injector jar 与 SHA-256 记录 |
| `~/.minecraft/versions/<id>/` | 版本 JSON、客户端 jar、natives、实例数据 |
| `~/.minecraft/libraries/` | 全局库 |
| `~/.minecraft/assets/` | 资源索引、objects、log_configs、虚拟资源 |
| `~/.minecraft/mods|resourcepacks|shaderpacks/` | 非隔离实例内容目录 |

版本隔离只改变“游戏数据目录”，`libraries` 与 `assets` 始终位于 `.minecraft` 根目录。

## 6. 核心链路

### 6.1 元数据

- 版本清单默认地址：`https://piston-meta.mojang.com/mc/game/version_manifest_v2.json`。
- 版本 JSON 下载后按清单中的 SHA-1 校验，再解析为 `VersionInfo`。
- 清单网络失败时回退 `version_manifest_v2.json` 磁盘缓存。
- `ManifestResolver` 负责 `inheritsFrom`：标量由子版本覆盖，game/JVM 参数合并，libraries 子版本优先，`jar` 默认继承。
- 规则由 `RuleEvaluator` 按顺序匹配，最后一个匹配规则决定 allow/deny；无规则默认允许。

### 6.2 下载

- 下载源模式：镜像、官方、自定义。镜像默认 BMCLAPI，最终仍追加原始官方 URL 作为兜底。
- `FileDownloader` 只保留候选源轮换和重试；`DownloadAttempt` 选择单流/分片，`SingleStreamDownload`、`SegmentedDownload` 和 `SegmentResumeState` 分别处理普通下载、分片与续传检查点。
- 已知大小且不少于 4 MiB 的文件先探测 HTTP Range；支持时最多 4 段并行，全局最多 8 个分段槽位。
- 分片下载使用 `.part` 和 `.part.json` 检查点，校验 ETag/Last-Modified，支持断点续传；Range 失效时清理分片并回退单流。
- 所有路径使用临时文件，大小与哈希/自定义校验通过后原子移动到目标；失败或取消清理临时文件。
- `DownloadExecutor` 使用 1–256 的并发数聚合多项进度；安装器依赖缺少声明大小时，从实际响应动态补齐总字节数。

### 6.3 实例与加载器

- 本地已有 `versions/<id>/<id>.json` 时优先使用本地版本，不重写 JSON。
- 远程安装使用官方版本 ID 拉元数据，可用独立实例 ID 命名目录；新实例先写版本 staging，client jar 一并暂存，成功后才原子发布。
- 基础版本安装补齐 client、libraries、natives、asset index、assets objects 和 Logging 配置。
- Fabric/Quilt 通过 Meta profile 安装：loader 库登记到共享库事务，版本目录先写 staging，校验成功后原子移动。
- Forge/NeoForge 下载官方 installer，优先提取 installer 内嵌 `maven/` 库，其余依赖使用共享库事务；installer 子进程失败时使用全新 staging 重试。
- Forge/NeoForge 安装器库首轮沿用 6 次下载，之后每 5 秒重试一轮，最多 10 轮；仍然失败就抛
  `loader.libraries.downloadFailed` 并停止安装。永久失效的库坐标不会再让任务无限挂起。
  重试轮不会重复累计进度总字节。
- OptiFine 仅在 Forge 组合中启用：先装 Forge，再运行 OptiFine 官方 installer；LaunchWrapper Forge
  合并库、注入 tweak 参数并移除会误加载的 `META-INF/mods.toml`，现代 Forge 保留 `mods.toml` 并把
  OptiFine jar 放入实例 `mods/`。
- 已知兼容冲突：OptiFine 1.20.1 HD U I6 不允许 Forge 47.4.27 及以上。

### 6.4 启动

`GameLaunchService.launch()` 的顺序：

1. `VersionInstaller.install()` 确保版本文件完整。
2. 按自动或手动模式选择 Java；自动模式读取版本 `javaVersion.majorVersion`，缺省为 8。
3. 按 `VersionIsolationMode` 解析游戏数据目录。
4. 可选写入首次游戏语言；应用 NeoForge 26.2 + Vulkan 修复。
5. 创建不可变 `LaunchPlan`，可选注入 authlib-injector。
6. 为旧资源索引准备 virtual assets，解压 natives。
7. 构建 classpath、JVM 参数和游戏参数，启动子进程。
8. 后台线程读取 stdout/stderr，转换 Log4j XML 为 `[HH:mm:ss] [线程/级别]: 消息`，退出时回调退出码。

Linux + LWJGL 2 启动前会异步检查 `xrandr`；缺失时前端显示非阻塞提示，但启动任务已经提交，不改变启动结果。

### 6.5 账号

- 离线账号：稳定离线 UUID，仅本地。
- 微软账号：OAuth 2.0 设备码 → Xbox Live → XSTS → Minecraft Services → entitlements/profile；accessToken 与 refreshToken 加密保存，启动前按过期时间刷新。
- Yggdrasil：metadata、authenticate、refresh、validate；支持多角色切换，启动刷新时把服务器最新角色名与角色列表写回账号。网络/5xx/限流按“暂不可用”分类，可继续使用已有 token。
- 实例账号优先，其次全局默认账号；未配置账号时主页可退回输入的离线用户名；游戏位置变化后可检测并套用旧位置的实例绑定。
- 第三方账号通过 authlib-injector `-javaagent` 注入，不修改版本 JSON、libraries 或 classpath。
- 尚未提供第三方服务器的两步验证/OAuth 辅助登录、账号头像和账号导入/导出。

### 6.6 内容下载

- `ModService` 聚合 Modrinth 与 CurseForge，支持 MOD、SHADER、RESOURCE_PACK、WORLD 四种内容类型；地图仅使用 CurseForge；内容写入和启停共用实例锁。
- Modrinth `.mrpack` 与 CurseForge `manifest.json` ZIP 整合包由独立安装器处理：先在隐藏 staging 实例安装依赖加载器、下载清单文件、解压 overrides 并写入整合包标记，改写版本 JSON/jar 后原子发布最终目录；地图和整合包解压都传播取消令牌。
- Modrinth 使用官方 v2 API；CurseForge 使用官方 v1 API，要求 API Key。
- 双来源（全部来源）搜索：单来源每页最多 50 条；合并时向两侧各请求 pageSize*2（上限 100），
  按下载量合并排序后裁剪回 pageSize，并返回请求的 pageSize，前端按 pageIndex*pageSize
  计算偏移时不会重复或跳过条目。
- 文件下载支持 SHA-1，CURSEFORGE 文件缺少 SHA-1 时可回退 MD5。
- CurseForge 详情页文件列表按 `pageSize=50` 抓取，最多 200 页（超出截断并 `WARN`），
  按实际返回条数推进 `index`；依赖名按 `API_BATCH_SIZE=100` 分批，单批失败回退为 `modId`；
  项目详情有 5 分钟、最多 64 项的实例级缓存。
- CurseForge 下载地址保留原始 URL，只在 URL 路径最后一段确实是文件名时替换为编码形式；
  地址为空或全部无法解析时才按 `fileId` 回退 CDN，低位补足三位（如 `1000/001`）。
- 图标由后端下载并缓存；Modrinth WebP 在后端转 PNG 后交给 JavaFX。
- 地图下载 ZIP 后由后端安全解压为实例数据目录下的 `saves/<世界名>`，已有同名世界不覆盖。
- 管理当前实例页可检查本地 Mod 更新：Modrinth 使用哈希匹配，CurseForge 使用 MurmurHash2 指纹匹配；更新在实例锁内 staging，备份旧文件后原子替换，设置失败时恢复。

### 6.7 设置、主题、语言和日志

- 设置写入由写锁串行化，使用临时文件 + 原子替换；损坏的 properties 会隔离后按默认值恢复。
- `theme.txt` 和首次主题文件复制使用临时文件 + 原子移动。
- 主题来自 `<data>/themes/*.css`，后端只持久化 ID，前端负责加载 CSS。
- 内置语言为 `zh_cn`、`zh_tw`、`en_us`、`fn_cn`、`ja_jp`、`ko_kr`、`fr_fr`、`de_de`、`ru_ru`、`la_la`、`bo_cn`；语言文件由生成器生成，前后端不手改 JSON。
- `LatestLogService` 异步写入 UI 日志；检测到异常/失败关键字或显式标记失败时，退出后额外压缩归档。

## 7. 前端架构

`CAMLApplication` 负责后端初始化、主题/语言加载、窗口几何、场景根切换和关闭清理。`MainView` 是应用壳层：

- 顶栏主导航：主页 / 下载 / 任务 / 实例 / 设置。
- 页面内容交给 `CamlPageHost`，支持页面与侧栏的淡入/位移过渡。
- 全局 `StackPane` 遮罩层承载 Java 下载、xrandr 提示等应用内弹窗。
- 底栏显示版本、后端就绪状态和数据目录。

页面控制器通过 `ControllerContext` 访问后端。控制器只处理参数、任务派发和 UI 回调，不直接触碰磁盘/网络/进程。

实例页（`InstancesView`）是唯一自带侧栏的非下载页面：左侧 `CamlSideNav` 列出全部游戏位置并提供“添加文件夹”遮罩表单，右侧 `CamlPageHost` 依次承载 `InstanceListView` → `InstanceDetailView` → `ManageInstancesView` / `InstanceResourcePackManagementView` / `ManageSavesView`，返回动作由 `BackNavigable` 逐级回退。主页二级页另有 `InstancePickerView`（选择当前实例）、`InstanceManagementView`（管理入口）和 `InstanceAccountView`（实例账号）。存档页当前只读：列出 `saves` 中的世界名与文件夹名，仅提供打开文件夹。

## 8. 并发与线程模型

后端所有阻塞操作由前端线程池移出 JavaFX Application Thread：

| 线程池 | 线程/并发 | 用途 |
|---|---:|---|
| `caml-download-worker` | 1 | 普通下载、目录检查等长任务 |
| `caml-settings-worker` | 1 | 设置写入 |
| `caml-check-worker` | 1 | 实例名、目录、启动环境检查 |
| `caml-metadata-worker` | 6 | 版本/加载器/Mod 元数据 |
| `caml-mod-icon-worker` | 8 | 图标下载 |
| `caml-mod-icon-retry` | 4 | 图标延迟重试 |
| `caml-java-worker` | 1 | Java 扫描、添加、下载 |
| `caml-launch-worker` | 1 | 游戏安装/启动 |

UI 更新统一切回 `Platform.runLater`。下载详情页每 200ms 轮询遥测，任务中心列表每 250ms 刷新，设置页内存监视每 500ms 读取一次。

## 9. 错误与安全

- 后端公开错误使用 `BackendError(code, args)`；前端通过 `LanguageTextProvider` 本地化，不显示服务器原文或 token。
- 路径写入统一经过 `SafePaths`，拒绝越界；下载/解压也检查路径。
- accessToken/refreshToken 使用 AES-GCM 加密后落盘；key 位于 `~/.caml/accounts/secret.key`，POSIX 下尽量收紧权限。
- 密码不落盘、不写日志；登录后由表单清除。
- 不打包 Minecraft 客户端 jar、assets、libraries 或游戏资源。

## 10. 测试与当前限制

当前测试共 133 个测试类、559 个测试方法，覆盖后端、前端和语言一致性；最近一次全量结果为 0 failure / 0 error / 0 skipped。`CAMLUI` 尚无单元测试（`:CAMLUI:test` 为 NO-SOURCE）。

当前明确未提供：

- 本地整合包导入/导出、更新/修复；Modrinth `.mrpack` 与 CurseForge 整合包安装已经可用。
- Mod 依赖的递归下载；详情页只展示依赖信息。
- 游戏进程停止按钮；后端 `GameProcess.stop()` 已有，前端未接入。
- 启动器隐藏 / 保留 / 关闭策略。
- 崩溃分析、异常退出分类与实例修复向导。
- 实例删除 / 重命名 / 复制 / 导出。
- 存档删除 / 备份 / 导入与截图管理。
- 服务器列表管理与服务器直连、quick play。
- 下载任务的暂停 / 继续 UI；自动断点续传已存在。
- 内容寻址缓存：同一文件被多个版本引用时仍会重复下载。
- 启动器自更新、代码签名和 macOS 正式包。
- 启动器版本号注入：应用内版本固定 `1.0-SNAPSHOT`，与打包版本号不联动。
- 更新检查与提示：不查询 releases、无更新徽标、无相关设置项。
- 更新包下载与 SHA-256 校验（校验和已随 release 发布，客户端不读取）。
- CurseForge 无内置可用 Key 时的自动获取；需要构建环境或系统属性提供 Key。
- Microsoft OAuth Client ID 未注入时无法登录微软账号。
- `settings.properties` 的 schema 版本化与迁移；`BackendError.code()` 仍是字符串。
- `CAMLUI` 组件库单元测试。

## 11. 启动器版本与更新（设计，尚未实现）

### 11.1 现状核查

| 事实 | 位置 | 后果 |
|---|---|---|
| 应用内版本号硬编码 `1.0-SNAPSHOT` | `CAMLBackend.VERSION`、`LaunchPlaceholders.LAUNCHER_VERSION` | 关于页与游戏内 `launcher_version` 都不是真实版本 |
| 打包版本号只进包元数据 | `gradle/packaging.gradle.kts` 的 `camlVersion` → jpackage `--app-version`、deb/rpm `Version` | 应用无法知道自己是哪个发布版 |
| `caml.properties` 不含版本号 | `CAMLBackend` 的 `generateBuildProperties` 只写 CurseForge Key 与 Microsoft Client ID | 没有"应用版本"的注入通道 |
| 无任何更新检查 | 全仓库只有 `AuthlibInjectorService` 的 authlib-injector releases 链接 | 用户既得不到通知也无升级入口 |
| 发布侧已可用 | `Package Linux` / `Package Windows` 在 `v*` tag 上 `gh release create` + 上传产物与 `SHA256SUMS-<platform>.txt` | 新版信息已公开，客户端不读取 |
| 无 apt/dnf 仓库 | README 让用户 `apt install ./xxx.deb` | 包管理器也无法升级 |
| 无代码签名 | 见 README「发布包不做代码签名」 | 静默自更新会引入供应链风险 |

release notes 目前由 `gh release create --notes "CAML $GITHUB_REF_NAME"` 生成，
内容只有标题，**没有变更说明**；若要在更新提示里展示"更新了什么"，必须先改发布流程，
把 `design/change-log.md` 的对应轮次提炼进 release notes（或改用 release 正文维护）。

### 11.2 版本号语义

三条编号必须统一，否则会出现"关于页说 A、安装包说 B、tag 说 C"：

- **git tag 是唯一真相**：`v<major>.<minor>.<patch>`。
- **包元数据**：`camlVersion` 取 tag 去掉 `v` 的部分，`camlRelease` 是打包序号（CI 用 PR 号或
  run number），只影响包名与 `Version:` 字段，**不参与应用内版本比较**。
- **应用内版本**：与 tag 相同。`-PcamlVersion` 应写入 `caml.properties`（例如
  `caml.version=1.0.0`），`CAMLBackend.VERSION` 与 `LaunchPlaceholders.LAUNCHER_VERSION`
  改为读取该属性；缺失时回退到 `dev`，避免把 `1.0-SNAPSHOT` 当成正式版本去比较。
- 未发布构建（`dev` / `SNAPSHOT` / 无 tag）**跳过更新检查**，否则开发者会持续看到误报。
- 比较使用自实现的三段数值比较，不能用字符串比较（`1.10.0 < 1.9.0` 会出错）。
- 同时把 `SourceAwareHttpClient` 与 `ModApiHttpClient` 里硬编码的 `User-Agent: CAML/1.0`
  改为带真实版本；GitHub API 强制要求 `User-Agent`，缺失或缺省值容易被限流/403。

### 11.3 分级方案

| 级别 | 内容 | 依赖 | 主要风险 |
|---|---|---|---|
| L0 版本号可信 | `caml.properties` 注入版本；`Version` record + 比较器；关于页显示真实版本；`User-Agent` 带版本 | 无 | 低；纯增量，可单独发布 |
| L1 检查与提示 | 后端 `update/` 包查询 `GET /repos/{owner}/{repo}/releases/latest`；解析 `tag_name` / `body` / `html_url` / `assets[]`；按平台与安装形态选 asset；关于页"检查更新"按钮 + 启动后静默检查一次；有新版时给非阻塞徽标；`updateCheckMode` 设置（自动 / 手动 / 关闭） | L0 | GitHub 未认证限流 60 次/小时/IP；必须缓存并静默失败 |
| L2 下载校验与引导 | 复用 `FileDownloader` 下载 asset 与 `SHA256SUMS-<platform>.txt`，校验后落到 `~/.caml/update/<version>/`；默认**引导**而非静默替换：Linux 打开目录并展示安装命令，Windows 启动安装包或提示解压 portable zip | L1 | 校验和与产物同源，只能防传输损坏，不能防仓库被攻破 |
| L3 签名后自更新 | Windows 由外部 helper 在进程退出后替换 `app/` 与 `runtime/`；Linux 需 root 或改用用户级安装；配合代码签名 | L2 + 代码签名 | 高；签名落地前不应实现 |

### 11.4 约束与设计要点

- **不走下载源镜像。** `SourceAwareHttpClient` 会按 `DownloadSource` 改写 URL（BMCLAPI 等只镜像
  Mojang，不镜像 GitHub）。更新检查应像 `ModApiHttpClient` 一样直连 GitHub，或把"非镜像 JSON
  GET"下沉为独立组件后再复用。
- **缓存与限流。** 结果写 `~/.caml/cache/update.json`，24 小时内不重复请求；403/限流按"暂时
  无法检查"处理，不报错、不阻塞启动、不进 UI 日志的错误级别。
- **启动路径零影响。** 检查必须走既有的 `caml-check-worker`（`ControllerContext` 已提供），
  失败静默；启动游戏流程不得等待更新检查。
- **安装形态识别。** 需要区分 deb / rpm / Windows EXE 安装式 / Windows portable zip / 源码运行：
  portable 无法自更新，只能提示下载新 zip；源码运行（`dev`）直接跳过。
- **asset 命名契约。** 现有产物名固定为 `caml-launcher-<version>-<release>-<platform>.{deb,rpm,exe}`、
  `...-portable.zip`，校验和文件名在上传时被改写为 `SHA256SUMS-linux.txt` /
  `SHA256SUMS-windows.txt`。客户端按这组名字匹配，改名即破坏更新链路。
- **预发布过滤。** `releases/latest` 不返回 prerelease/draft，但若将来改用 `releases` 列表，
  必须显式过滤 `prerelease` 与 `draft`。
- **多语言。** 新增提示文案必须通过 `CAMLLanguage` 生成器登记（`update.*` 键），不手改 JSON。
- **错误码。** 复用 `BackendError` 约定，新增 `update.checkFailed` 等稳定 code；本轮已记录
  "`BackendError.code()` 仍是字符串"这一既有技术债。
- **不需要的东西（明确不做）**：增量/差分更新、内嵌遥测或使用统计、强制更新（除非将来需要
  "旧版 Key 失效"这类场景，届时改为维护独立版本清单而非直接读 releases）。

### 11.5 规划中的接口形态

仅作为实现参考，当前代码中不存在：

```text
backend/update/
  UpdateService      查询、缓存、比较、平台 asset 选择
  UpdateInfo         最新版本、当前版本、是否可更新、产物列表、发布时间、说明、发布页
  UpdateAsset        name、url、size、sha256、platform、安装形态
api/BackendUpdate    facade：checkForUpdate() / downloadUpdate(asset, listener) / launchInstaller()
settings             新增 updateCheckMode（AUTO / MANUAL / OFF）与 lastUpdateCheckEpoch
cache                ~/.caml/cache/update.json
```

前端侧：`AboutSettingsView` 增加"检查更新"与结果行；`MainView` 顶栏在有新版时显示非阻塞徽标，
点击进入关于页。不新增独立页面。

### 11.6 测试要点

- 版本解析与比较：`v1.0.0` / `1.0.0` / `1.0.0-1` / `dev` / 非数字段；`1.10.0 > 1.9.0`。
- asset 选择：Linux deb 安装版、Linux rpm、Windows EXE、Windows portable、无法识别的形态。
- 网络异常：本地 `HttpServer` 模拟 200 正常、404 无 release、403 限流、超时、坏 JSON，
  断言全部落入"暂时无法检查"且不抛到 UI。
- 缓存：24 小时内第二次调用不发起请求；手动检查强制刷新。
- 未发布构建跳过检查。

## 12. 相关文档

- [change-log.md](change-log.md)（按轮次记录已落地的修复与未实施项）
- [version-download-and-launch.md](version-download-and-launch.md)
- [auth.md](auth.md)
- [runtime.md](runtime.md)
- [ui.md](ui.md)
- [Implement.md](Implement.md)
- [package.md](package.md)