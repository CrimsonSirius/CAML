# CAML A03-R7-A 共享 Mod 物理资源身份与并发冲突审计

> 审计日期：2026-12-29。
> 审计基线：`de7c55d77308aa7d09b196098aa11865dc8ed608`（分支 `namelessgod2008`，tree `d285c1ba7014565f5a5e8771f97066189624ffda`）。
> 参考基线 `7794cfeb09b17a0203748b92fcb35cafac3c2813` 在当前本地对象库中不存在；任务书确认其与 `de7c55d` tree 相同。
> 本轮只进行只读审计、仓库外隔离副本实验与文档编写；未修改正式生产代码、正式测试代码、Gradle、CI、语言或配置格式。

实验证据标记：

- **正式代码直接复现**：使用正式仓库编译产物和公开业务 API，在没有生产代码插桩的隔离副本中执行。
- **隔离副本插桩实验**：在仓库外隔离副本为确定性交错窗口加入局部钩子，正式仓库未保留任何钩子。
- **静态代码推导**：以当前源码调用关系和锁对象字段为依据，未作为实际运行结果。
- **平台限制 / 尚未验证**：当前 Linux 环境无法证明或本轮未执行的部分。

## 1. 审计基线与环境

- 实际 HEAD：`de7c55d77308aa7d09b196098aa11865dc8ed608`；分支 `namelessgod2008`；初始工作区干净。
- 运行环境：Linux `7.3.11-zen1-2-zen` x86_64，Java `25.0.5.1`（Oracle GraalVM `25.6.5.1+4.1`），Gradle Wrapper。
- 已确认前置类型存在：`InstanceInstallLock`、`ModUpdateTransaction`、`ModToggleTransaction`、`ModStateSettingsRepository`、`ModStateLifecycleIntegrationTest`、`ModStateMigrationCoordinator`、`ContentInstallTarget`、`ModUpdateKey`、`ManagedDownload`、`ManageInstancesView`。
- 所有实验使用仓库外临时目录和 `127.0.0.1` 本地 `HttpServer`；使用合法 SHA-1、真实文件字节和带超时的确定性屏障；未使用真实游戏目录、真实账号、公网下载或 `Thread.sleep`。
- 正式仓库未新增探针、编译产物或故障开关。隔离副本在审计结束后清理。

## 2. 现有业务入口清单

### 2.1 正式写入与文件事务入口

| 类与方法 | 正式调用方 | 入口类型 | 操作 | 目标目录计算与隔离来源 | 读取当前隔离设置 | 绑定显式目标 | 实例锁 | 文件锁 | 配置锁 | 取消 | 可能与另一实例共享真实目录 | 与其他写入路径的冲突类型 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| `BackendInstances.setModDisabled` 旧重载 | 兼容 API；当前管理页走 `ContentInstallTarget` 重载 | public | 写 | 锁内 `configuredModIsolation()`，随后 `InstanceInspector.dataDirectory(...).resolve("mods")` | 是（`versionIsolationModeStrict`） | 否 | 是 | 否（仅实例锁文件） | `SettingsStore.computeStrict` 内 | 无令牌；仅等待锁可中断 | 是（NONE） | 与更新、普通下载、OptiFine、另一 NONE 启停冲突 |
| `BackendInstances.setModDisabled` 显式重载 | `InstanceContentViewModel.setModDisabled(target, ...)` → `ManageInstancesView` | public | 写 | 调用方 `VersionIsolationMode` + 实例布局；modpack 强制 FULL | 否 | 是 | 是 | 否 | `SettingsStore.computeStrict` 内 | 无令牌；仅等待锁可中断 | 是（NONE） | 同上 |
| `ModToggleTransaction.execute` | `BackendInstances.setModDisabledLocked` | 内部 | 写 | 由调用方传入的目录布局决定；检查唯一候选、目标冲突后移动 | 否 | 否 | 要求调用线程已持有 | 文件身份凭据不是互斥锁 | `setModDisabledForDirectory` 内 | 无 | 是 | 与另一个启停/更新/普通下载竞争同一路径与配置键 |
| `BackendInstances.updateInstanceMod` 旧重载 | `InstanceContentViewModel.updateInstanceMod` 旧兼容链 | public | 写 | 锁内 `configuredModIsolation()`；`ModUpdateTransaction` 内解析目录 | 是（严格） | 否 | 是 | 否 | 读/写目录快照时 | 方法内新建令牌；调用方无令牌 | 是（NONE） | 与启停、普通下载、另一更新路径竞争源/目标和目录状态 |
| `BackendInstances.updateInstanceMod` 显式重载 | `ContentDownloadViewModel.startModUpdate` 正式管理页 | public | 写 | 调用方 `VersionIsolationMode`；modpack 强制 FULL | 否 | 是 | 是 | 否 | 读/写目录快照时 | 调用方令牌 | 是（NONE） | 同上 |
| `ModUpdateTransaction.execute` | `BackendInstances.updateInstanceModLocked` | 内部 | 写 | 调用方传入实际 `modsDirectory`；staging、备份、发布、删除旧源 | 否 | 否 | 要求外层已持有 | 否 | `configuredDisabled` 读、`replaceModStateForDirectory` 写 | 令牌 | 是 | 与启停/普通下载/另一更新竞争源、目标、目录状态 |
| `ModService.download`（`BackendDownloads.downloadMod` / `downloadContent(MOD)`） | 前端旧内容入口、正式内容详情入口（MOD 类型） | public/internal | 写 | 调用方 `VersionIsolationMode`；`contentDirectory` + `SafePaths`；普通文件直接写目标 | 否 | 是（`ContentInstallTarget` 或参数） | 是 | 否 | 无 | 令牌 | 是（NONE） | 直接覆盖目标；无源备份/目录状态校验；冲突时无统一目录互斥 |
| `ModpackInstaller.install` | `BackendDownloads.installModpack` | public | 写 | 新建实例 staging `versions/.caml-modpack-stage-*`；marker 强制 FULL；实例目录内 `mods` | 否（由新实例/marker 决定） | 新实例目标 | 多实例排序锁（目标、minecraft、staging） | 共享库锁通过 `InstallationCoordinator` | 无 | 令牌 | 否（不写既有共享 NONE 目录） | 与同实例安装/版本目录操作；不与既有 NONE `mods` 冲突 |
| `OptiFineForgeIntegration.prepareModernForgeMod` / `PendingOptiFineMod.publishIfNeeded` | `OptiFineInstaller` 的 NONE 安装路径 | 内部 | 写 | `GameDataLayout.effectiveIsolation`；NONE 写 `<game>/mods`，FULL 写版本 staging | 由安装隔离来源决定 | 是（版本 staging/目标） | 安装器持有实例锁 | 进程内静态条纹锁（按目标父目录） | 无 | 安装令牌 | 是（NONE） | 写共享 root `mods` 时不使用实例/更新目录锁；只与另一 OptiFine 发布共享条纹锁 |

### 2.2 读取、路径与配置入口

| 类与方法 | 正式调用方 | 入口类型 | 操作 | 目标目录计算与隔离来源 | 隔离设置读取 | 显式目标 | 实例锁 | 文件锁 | 配置锁 | 取消 | 共享目录 | 冲突类型 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| `BackendInstances.inspectInstance` | 管理页、更新检查、`checkInstanceModUpdates` | public | 读 | `InstanceInspector.inspectWithModState`；`configuredModIsolation()` | 是（严格） | 否 | 否 | 否 | `configuredDisabledModsForDirectory` 读取时 | 无 | 是 | 可见更新/启停中间状态；不修改文件 |
| `BackendInstances.checkInstanceModUpdates` | 管理页 `loadUpdates` | public | 读 | 复用 `inspectInstance`，随后解析元数据与本地文件 SHA-1 | 是/显式重载 | 可选 | 否 | 否 | 读取时 | `InterruptedException`，无调用方令牌 | 是 | 与 T26 同样的读取一致性窗口 |
| `BackendInstances.loadInstanceModIcon` | 内容/实例页 | public | 读 | `InstanceModIconService.load`；严格隔离/显式隔离 | 旧入口是；显式重载否 | 可选 | 否 | 否 | 否 | 无 | 是 | 可能读取正在被替换的普通文件 |
| `BackendInstances.modsDirectory` | 页面/测试 | public | 路径计算 | `ModService.modsDirectory` → `InstanceLayout` | 否（由参数决定） | 是 | 否 | 否 | 否 | 无 | 是（NONE） | 无写入 |
| `BackendInstances.openInstanceContentFolder` | 管理页打开文件夹 | public | 目录创建/打开 | `InstanceInspector.contentDirectory`；旧重载使用普通 `configuredIsolation()`，显式重载使用参数 | 旧重载是（普通读取） | 可选 | 否 | 否 | 否 | 无 | 是 | 可能在更新期间创建/打开共享目录，不提供一致性 |
| `SettingsService` / `ModStateSettingsRepository` | 所有 Mod 状态读写 | public/internal | 配置读/写 | `SettingsStore` 的 `settings.properties`，不直接操作 Mod 文件 | 否 | 目录键 | 不自取实例锁 | 否 | 自身 `writeLock` | 无 | 配置按 `modsDirectory` 记录，供不同实例共享 | 同一 `SettingsStore` 内串行；不同实例对象不共享锁（T30） |

结论：Mod 目录的真实写入路径不只有 `BackendInstances`。`ModService.download` 的 MOD 类型、`ModUpdateTransaction`、`ModToggleTransaction`，以及 NONE 模式下 `OptiFine` 的共享 root `mods` 发布都可能触及同一真实目录；Modpack 当前主要写新建实例 staging/版本目录，不与既有 NONE 目录共享写入。

## 3. 目录布局及状态身份

- `InstancePaths` 将 `gameDirectory` 转为 `toAbsolutePath().normalize()`；`InstanceLayout` 解析版本目录；`GameDataLayout.effectiveIsolation` 检测版本目录下的 `.caml-modpack.json` 并强制 FULL。
- 实际 Mod 目录：
  - NONE：`<game>/mods`；
  - FULL：`<game>/versions/<instance>/mods`；
  - 整合包：即使请求 NONE，实际仍为 FULL 的版本目录。
- `InstanceInstallLock` 身份：规范化 `gameDirectory.resolve(instanceId.trim())` 的 SHA-256；文件锁位于 `<game>/versions/.caml-locks/<hash>.lock`。它绑定实例，不绑定实际 `modsDirectory`。
- `ModUpdateKey` 身份：`(ContentInstallTarget, currentFileName)`；`ContentInstallTarget` 包含规范化绝对 `gameDirectory`、trim 后的 `instanceId` 和 `VersionIsolationMode`。它是前端活动任务去重键，不包含实际文件系统身份，也不是后端文件锁。
- `ModStateKey` 身份：`正常化绝对 modsDirectory + baseFileName`；`baseFileName` 不含 `.disabled`。它不是旧 `instanceKey`；旧 `instanceKey` 只用于 `disabledMods` 历史兼容和账号绑定。
- `toAbsolutePath().normalize()` 是词法规范化，不解析符号链接、挂载点或大小写别名。T11 实测父目录符号链接可让两个不同词法路径指向同一真实文件，但 `InstanceInstallLock` 与 `ModStateKey` 仍不同。

## 4. 实例锁与现有配置锁

### 4.1 `InstanceInstallLock`

`InstanceInstallLock.acquire(gameDirectory, instanceId)` 的当前行为：

1. 以 `gameDirectory.toAbsolutePath().normalize().resolve(instanceId.trim())` 计算实例身份；
2. 进程内 `ConcurrentHashMap<String, ReentrantLock>` 按身份取可重入锁，默认等待上限由 `InstallationLockSupport.DEFAULT_TIMEOUT` 提供（5 分钟）；
3. 同一线程通过 `HOLD_COUNTS` 重入，只在最外层获取/释放文件锁；
4. 文件锁路径为 `<game>/versions/.caml-locks/<sha256>.lock`；尝试间隔 25ms，可被线程中断；
5. 获取实例锁会创建 `.caml-locks` 目录，即使实际 `mods` 目录尚未创建。

重要边界：锁身份是实例，不是实际目录。两个 NONE 实例 A/B 解析到同一个 `<game>/mods`，但持有两把不同的实例锁；同一实例的 NONE 与 FULL 即使目录不同，也持有同一把实例锁。

### 4.2 `SettingsStore.writeLock`

- `SettingsStore` 的 `writeLock` 是实例字段（`private final Object writeLock = new Object()`），不是全局静态锁。
- `SettingsService` 构造器每次都创建新的 `SettingsStore`；当前一个 `CAMLBackend` 内部通过一个 `SettingsService` 共享同一 `SettingsStore`。
- `load`、`update`、`compute`、`loadStrict`、`computeStrict` 均在该 `writeLock` 内执行；`computeStrict` 对同线程嵌套严格写事务抛 `IllegalStateException`，并校验序列化往返。
- `SettingsStore` 不获取 `InstanceInstallLock`、`SharedLibraryLock` 或 `PendingOptiFineMod` 锁；当前配置读/写多在实例锁内部被调用，形成“实例锁 → 配置锁”的单向关系。
- 两个独立 `SettingsService` 对象即使指向同一配置文件，也各自持有不同 `writeLock`（T30 静态结论）。正常生产入口由 `CAMLBackend.start()` 获取 `SingleInstanceLock`（按 `dataDirectory` 的进程信号量 + `.instance.lock` 文件锁）阻止同一数据目录的第二个 Backend；本轮没有绕过该保护来制造生产场景。

### 4.3 其他锁

- `SharedLibraryLock`：按规范化 `librariesRoot` 的进程内公平读写锁 + 文件锁，主要覆盖共享库安装；`InstallationCoordinator` 在实例锁之后使用它。
- `PendingOptiFineMod`：按目标 `mods` 父目录的 64 条静态 `ReentrantLock` 条纹锁；它当前只协调 OptiFine 发布自身，不与 `InstanceInstallLock` 或 Mod 更新锁共享。
- `FrontendServices.downloadChannelLock`：保护受管/旧下载登记和关闭；`DownloadTaskLifecycle` 使用任务监视器；`ManagedDownload` 在提交终态前移出活动集合，FX 回调通过 `Platform.runLater` 延迟交付。

## 5. T01–T14 资源身份矩阵

证据说明：T01–T08、T10、T11、T12 的实际路径与锁身份由仓库外 `R7AIdentityProbeTest` 在 Linux 临时目录验证；T09 的 Windows/大小写不敏感行为为平台限制；`ModUpdateKey`、`ModStateKey` 的相等性按当前源码身份公式映射（实际路径/实例键已验证，未以反射改变私有类型）。

| 场景 | gameDirectory / instance / 请求模式 | effectiveIsolation | 实际 modsDirectory | 实例锁相同？ | ModUpdateKey 相同？ | ModStateKey 相同？ | 真实文件系统资源可能相同？ | 写入冲突结论 |
|---|---|---|---|---|---|---|---|---|
| T01 | 同一 game / A / NONE | NONE | `<game>/mods` | 自身锁相同（自比较） | 相同 | 相同 | 是（同一路径） | 同一实例串行，无并发冲突 |
| T02 | 同一 game / A、B / NONE | NONE | 两实例均为 `<game>/mods` | 否 | 否（target 的实例不同） | 是（同目录 + 同基础名） | 是 | **是**：不同实例锁可同时写同一目录/配置键 |
| T03 | 同一 game / A、B / FULL | FULL | `<game>/versions/A/mods`、`<game>/versions/B/mods` | 否 | 否 | 否 | 否 | 否（不同实际目录） |
| T04 | 同一 game / A / NONE 与 FULL | NONE/FULL | `<game>/mods`、`<game>/versions/A/mods` | 是（同 game+instance） | 否（target 隔离模式不同） | 否 | 否 | 物理目录不冲突；实例锁会串行化同实例操作 |
| T05 | 同一 game / 普通 A / 整合包 P（均请求 NONE） | A=NONE；P=FULL | `<game>/mods`、`<game>/versions/P/mods` | 否 | 否 | 否 | 否 | 否；marker 强制 FULL |
| T06 | 不同 game1、game2 / 同名 A / NONE | NONE | 各自 `<game>/mods` | 否 | 否（gameDirectory 不同） | 否 | 否 | 否 |
| T07 | 同一 game 与 `game/../game` / A / NONE | NONE | 规范化后同一 `<game>/mods` | 是（实测） | 是 | 是 | 是 | 同实例锁串行；词法等价路径被归一 |
| T08 | 带 `.` / `..` 的等价路径 / A / NONE | NONE | 规范化后同一 `<game>/mods` | 是（实测） | 是 | 是 | 是 | 同上 |
| T09 | 大小写不同的 `mods` / `Mods` 或文件名 | 依平台 | Linux 为不同目录；Windows 可能别名 | 词法不同（Linux 实测不同） | 词法不同 | 词法不同 | Linux 否；大小写不敏感平台可能相同 | **平台相关**；未在 Windows 实机验证 |
| T10 | 同一 game / A / NONE，mods 尚不存在 | NONE | 目标路径存在但目录未创建 | 身份可计算（锁会创建 `.caml-locks`） | 按同 target+name 计算 | 按同目录+name 计算 | 创建后可能相同；当前无文件 | 尚无资源；启停拒绝缺目录，下载可创建父目录 |
| T11 | 同 game / A / NONE；`mods` 或父目录为符号链接/别名 | NONE | 词法路径保持别名形式 | 同一词法路径同；父目录别名不同（实测 `false`） | 同左（词法 target） | 同左 | **是**（`Files.isSameFile=true`） | **是**：同一真实文件但不同锁/状态身份；启停拒绝 symlink 目录，普通下载可能跟随 |
| T12 | 同 game / A / NONE；`a.jar` 与 `b.jar` 为硬链接 | NONE | 同 `<game>/mods` | 同实例相同 | 否（currentFileName 不同） | 否（baseFileName 不同） | 是（同 inode，`Files.isSameFile=true`） | 文件名层面不冲突；身份/内容假设不一致，删除或替换一个链接不会删除另一个链接 |
| T13 | 同 game / A / NONE；不同 Mod 文件 `a.jar`、`b.jar` | NONE | 同 `<game>/mods` | 同实例相同 | 否 | 否 | 否（不同物理文件） | 同实例锁串行；不同 NONE 实例可并发写不同目标 |
| T14 | 同 game / A / NONE；旧文件 `old.jar`，目标 `new.jar` | NONE | 同 `<game>/mods` | 同实例相同 | 否（当前源名与另一源名不同；目标名不进入 ModUpdateKey） | 否（旧/新 baseFileName 不同） | 否（文件名不同） | 同一更新事务内按 `createOnly`/删除旧源处理；并发同目标见 T19 |

补充实测：T11 中 `game-link/mods` 与 `game/mods` 的 `Files.isSameFile` 为 `true`，但 `InstanceInstallLock` 身份和 `ModStateKey` 词法路径均不同；`toAbsolutePath().normalize()` 未解析该父目录符号链接。

## 6. T15 核心并发缺陷及串行对照

### 6.1 T15-A 串行对照：B 先启用，再由 A 更新

初始：`<game>/mods/old.jar` 内容 `old`，配置层 `modStateSnapshot` 为 `old.jar=DISABLED`，物理文件仍是 `old.jar`（不是 `.disabled`）。

执行顺序：B `setModDisabled(..., "old.jar", false, NONE)` → 确认旧文件与配置层变为 ENABLED → A `updateInstanceMod(old.jar → new.jar)`。

实测结果（正式代码直接复现）：

- B 成功，`old.jar` 仍存在且内容为 `old`，配置层 `old.jar` 为 `ENABLED`；
- A 成功，最终目录只有 `new.jar`，内容为 `new`，快照 `new.jar=ENABLED`，`old.jar` 旧键移除。

### 6.2 T15-B 串行对照：A 先更新，再由 B 启用

初始夹具完全相同，先执行 A 更新，再执行 B 启用 `old.jar`。

实测结果（正式代码直接复现）：

- A 成功，最终为 `new.jar.disabled`，内容 `new`，快照 `new.jar=DISABLED`；
- B 失败（`IOException`，旧源 `old.jar` 不存在）；
- 最终目录保持 `new.jar.disabled`，内容 `new`。

### 6.3 T15-C 并发交错（五轮）

初始夹具同上；同一个 `CAMLBackend`、同一个 `gameDirectory`、同一个 `dataDirectory`。A 在显式 `updateInstanceMod(..., NONE, listener, token)` 中进入本地 HTTP 下载后暂停；B 在独立工作线程调用 `setModDisabled(game, "B", "old.jar", false, NONE)`；确认 B 的 Future 在 HTTP 响应释放前返回，再释放 A 响应。

五轮均得到相同结果（正式代码直接复现，`R7AProbeTest`，5/5）：

| 轮次 | A 结果 | B 结果 | HTTP | 最终目录条目 | 文件字节 | `old.jar` 快照 | `new.jar` 快照 | A/B 扫描 | staging | 重建后扫描 |
|---|---|---|---|---|---|---|---|---|---|---|
| 1 | 成功 | 成功 | 1 | `[new.jar.disabled]` | `new` | null | `DISABLED` | 均 `[new.jar:false]` | 无 | 均 `[new.jar:false]` |
| 2 | 成功 | 成功 | 1 | `[new.jar.disabled]` | `new` | null | `DISABLED` | 均 `[new.jar:false]` | 无 | 均 `[new.jar:false]` |
| 3 | 成功 | 成功 | 1 | `[new.jar.disabled]` | `new` | null | `DISABLED` | 均 `[new.jar:false]` | 无 | 均 `[new.jar:false]` |
| 4 | 成功 | 成功 | 1 | `[new.jar.disabled]` | `new` | null | `DISABLED` | 均 `[new.jar:false]` | 无 | 均 `[new.jar:false]` |
| 5 | 成功 | 成功 | 1 | `[new.jar.disabled]` | `new` | null | `DISABLED` | 均 `[new.jar:false]` | 无 | 均 `[new.jar:false]` |

顺序证据：B 的 `Future.get(10s)` 在 `releaseResponse.countDown()` 之前正常返回；A 的 `Future.get(10s)` 在释放之后返回。即 B 完成时间早于 A 下载释放时间，A 完成时间晚于释放时间。每轮初始配置创建产生 1 个首次备份，更新未增加备份；staging 在成功后清理。

根因（正式代码只读推导，与实际结果一致）：

1. `BackendInstances.updateInstanceModLocked` 在下载前把 `wasDisabled` 计算为 `configuredDisabled.read() || source.disabled()`；
2. A 在 B 启用前读到 `old.jar=DISABLED`，因此固定计划发布 `new.jar.disabled`；
3. A 下载期间 B 只持有 B 实例锁，没有与 A 的 A 实例锁冲突；B 把同一目录的显式状态写成 `old.jar=ENABLED`；
4. A 下载完成后 `verifyUpdateSourceUnchanged` 复核的是文件路径/大小/摘要/身份和目标冲突，**没有重新读取配置层有效禁用状态**；
5. A 使用冻结的 `wasDisabled=true` 发布 `new.jar.disabled`，再调用 `replaceModStateForDirectory` 将 `old.jar` 删除并写入 `new.jar=DISABLED`，覆盖了 B 的 ENABLED 状态。

该结果与 T15-A、T15-B 两个串行对照的顺序性不一致，确认为生产并发缺陷。

## 7. T16–T30 并发实验结果

| 编号 | 来源 | 实际结果与结论 |
|---|---|---|
| T16 | 正式代码直接复现 | A 更新暂停时，对同一实例 A 调用 `setModDisabled`；B 等待，`Future.get(250ms)` 超时；独立 `InstanceInstallLock.acquire(A, 120ms)` 抛出 `InstallationLockTimeoutException`，证明 A 持有实例锁。释放下载后 A 成功，等待的启停随后以 `IOException`（旧源已消失）结束；最终 `[new.jar]`。实例锁对同实例有效。 |
| T17 | 正式代码直接复现 | A（NONE）下载暂停时，B（NONE）执行 `setModDisabled(old.jar, true)` 成功把 `old.jar` 改为 `old.jar.disabled`，在 A 释放前完成；A 释放后在源复核阶段以 `IOException` 失败，最终 `[old.jar.disabled]`，状态 `old.jar=DISABLED`，没有 `new.jar`。跨实例启停可越过 A 的下载窗口，但文件复核阻止了错误发布。 |
| T18 | 正式代码直接复现 | A/B 均更新同一 `old.jar`，分别到 `a-new.jar`、`b-new.jar`。两个操作都进入 HTTP 下载；A 先提交时 A 成功、B 以 `IOException` 失败，最终仅 `a-new.jar`；B 先提交时 B 成功、A 失败，最终仅 `b-new.jar`。两种顺序均无错误删除，但存在无目录互斥的重复下载和失败方网络成本。 |
| T19 | 正式代码直接复现 | A 更新 `a.jar→target.jar`、B 更新 `b.jar→target.jar`，两者均进入下载。A 先提交时 A 成功、B 以 `IOException`（目标已存在）失败，保留 `b.jar`；B 先提交时对称。两种顺序均保护 loser 源文件，目标内容为 winner，快照目标为 ENABLED。 |
| T20 | 正式代码直接复现 | A 更新 `old.jar→new.jar`，B 通过正式 `BackendDownloads.downloadMod`（`ModContentType.MOD`）写同一 `new.jar`，两者均暂停在 HTTP。A 先提交再释放 B：A 成功后 B 直接把 `new.jar` 字节覆盖为 `b-new`，最终 `old.jar` 不存在、快照仍为 A 写入的 `new.jar=ENABLED`，**普通内容下载覆盖了更新结果**。B 先提交：B 写入 `new.jar`，A 以 `IOException`（目标已存在）失败，`old.jar` 保留，快照无 `new.jar`。普通下载没有与更新共享的目标/状态保护。 |
| T21 | 隔离副本插桩实验 | 在隔离副本的 `ModToggleTransaction` 解析候选后插入确定性屏障。相反目标（A 禁用、B 启用）：A 先提交后 B 仍以旧候选 `needsMove=false` 提交 ENABLED；最终物理文件 `[old.jar.disabled]`，快照却是 `old.jar=ENABLED`，扫描因物理后缀仍为禁用，出现配置与物理状态不一致。相同目标（均禁用）：A 后物理移动成功，B 在旧源上以 `NoSuchFileException` 失败；最终 `[old.jar.disabled]`、快照 `DISABLED`。 |
| T22 | 正式代码直接复现 | 两个 NONE 实例分别更新不同源/不同目标（`first.jar→first-new.jar`、`second.jar→second-new.jar`），两者均进入下载并最终成功，目录为 `[first-new.jar, second-new.jar]`，两份内容与各自快照 ENABLED 正确。当前不同目标仍可并行；未来目录级锁会增加同目录串行化成本。 |
| T23 | 正式代码直接复现 | 两个 FULL 实例在各自版本目录更新同名文件，均进入下载并成功，A 目录为 `a-new`、B 目录为 `b-new`，两个目录状态均为 ENABLED。不同 FULL 实例目前独立；未来资源锁不得全局串行化。 |
| T24 | 正式代码直接复现 | 普通 NONE 实例 A 与带 `.caml-modpack.json` 的 P 均以 NONE 入口更新同名文件；P 的 effectiveIsolation 为 FULL，最终 root 为 `root-new`、P 版本目录为 `pack-new`，两边成功，无额外资源冲突。 |
| T25 | 正式代码直接复现 | `game` 与含 `..` 的等价路径指向同一实例时，实例锁相同（`InstanceInstallLock.acquire` 超时验证），`modsDirectory` 规范化相同；状态键使用相同规范化目录。 |
| T26 | 隔离副本插桩实验 | 在隔离副本的 `ModUpdateTransaction` 发布前加入两个确定性屏障。下载阶段目录出现 `.caml-mod-update-*` 与 `old.jar`，但 `inspectInstance` 因只扫描普通文件忽略 staging 目录，只看到 `old.jar:false`；`createOnly` 后、删除旧源前同时出现 `old.jar` 与 `new.jar.disabled`，扫描/检查看到两个条目；删除旧源后、配置提交前只剩 `new.jar.disabled`，`snapshotOld=DISABLED`、`snapshotNew=null`；提交后新键才变为 `DISABLED`。这是无读锁时的中间视图边界，不应直接等同于文件损坏；页面代次只在成功后刷新。 |
| T27 | 正式代码直接复现 | 等待同一实例锁期间：token 取消后线程仍等待（250/300ms Future 超时，`waitingAfterCancel=true`），释放首个更新后获得锁，随后因 `throwIfCancelled` 以 `InterruptedException` 失败并退出；物理 `Future.cancel(true)` 可使等待线程在释放前退出（`exitedBeforeRelease=true`）。预取消令牌在入口即失败（既有 `ModStateLifecycleIntegrationTest#t22PreCancelledThenFreshTokenSucceeds` 覆盖）。当前 `InstanceInstallLock` 没有 token 感知等待，token 取消本身不能中断锁等待；物理中断可以。 |
| T28 | 正式代码直接复现 | 先因目标冲突使 A 更新失败（HTTP 0），随后 B 启停成功；移除测试夹具创建的冲突目标后，A 更新成功并得到 `[new.jar.disabled]`。失败路径释放实例锁和配置锁，无永久等待，后续合法操作可执行。 |
| T29 | 静态代码推导 | 正式更新由 `downloadExecutor` 执行，正式启停由 `settingsExecutor` 执行；`ModUpdateKey` 为 `(ContentInstallTarget, currentFileName)`，不同实例 target 不同；`ManageInstancesView` 行按钮只检查本行 `activeTask` 与更新可用性，不检查共享目录的其他实例任务。A 页面关闭只解除自身监听，B 页面可继续对共享目录发更新/启停，故 T15-C 可由正式前端路径触发。未执行真实 JavaFX 页面复现，仅作调用链/按钮条件静态验证。 |
| T30 | 静态代码推导 | `SettingsStore.writeLock` 是实例字段，`SettingsService` 每次构造新 `SettingsStore`；独立 `SettingsService` 对象指向同一文件时锁不共享。当前正常生产单后端由一个 `SettingsService` 共享锁；`CAMLBackend.start()` 通过 `SingleInstanceLock`（dataDirectory 级）阻止同一数据目录的两个生产 Backend。未通过关闭单实例保护或并发破坏夹具来伪造生产场景。 |

## 8. 前端正式调用链及可达性

### 8.1 正式链路与执行器

```text
ManageInstancesView
  → HomeViewModel.startModUpdate
  → DownloadsViewModel.startModUpdate
  → ContentDownloadViewModel.startModUpdate
  → DownloadTaskRunner.startManaged
  → FrontendServices.startManagedDownload
  → createManagedDownload / new ManagedDownload / bindCancelAction / tasks.register
  → submitManagedDownload（activeManagedDownloads + downloadExecutor）
  → ManagedDownload.runWork
  → BackendInstances.updateInstanceMod 显式重载
  → ModUpdateTransaction
```

- 正式 Mod 更新使用共享单线程 `downloadExecutor`；`ModUpdateRequest` 冻结 `ContentInstallTarget`、当前基础文件名和 `ModFile`；不捕获 `DownloadTaskSnapshot`。
- 正式启停由 `InstanceContentViewModel.setModDisabled` 经 `context.runSettings` 进入独立的 `settingsExecutor`；因此同一前端进程内，A 的更新（download lane）与 B 的启停（settings lane）可以同时执行，后端分别持有 A/B 实例锁，T15-C 可从正式前端路径到达。
- 旧 `DownloadsViewModel.downloadMod`/`downloadContent`/`installModpack` 和 `InstanceContentViewModel.updateInstanceMod` 仍走 `runDownload`/`AsyncTaskHandle`，共享同一 `downloadExecutor`；它们不是正式管理页 Mod 更新路径。

### 8.2 页面去重、按钮与关闭

- `ContentDownloadViewModel.activeModUpdates` 的键是 `ModUpdateKey(target, currentFileName)`，其中 `target.instanceId` 区分 A/B；两个 NONE 实例共享物理目录但键不相同，无法去重到同一任务。
- `submittingModUpdates` 也只按同一 `ModUpdateKey` 防重入。
- `ManageInstancesView.refreshUpdateRow` 只在当前行没有活动任务且更新可用时禁用更新按钮；`toggleMod` 只禁用当前按钮，未检查共享目录其他页面的更新。故 A 页面在下载、B 页面仍可点击启停。
- `ManageInstancesView.dispose()` 解除页面观察并关闭页面作用域，不取消 `DownloadTask`；`MainViewModel`/`FrontendServices.shutdown()` 才关闭下载通道并取消活动受管任务。页面重建通过 `activeModUpdate` 恢复观察。
- 成功后的 `modUpdateGeneration` 只解决页面旧扫描覆盖问题，不能阻止更新期间的启停写入，也不能保护两个页面的并发操作。

结论：正式前端没有共享目录级互斥；`ModUpdateKey` 是业务去重身份，不是资源锁身份。本轮未运行真实 JavaFX 页面实验，以上为静态调用链和按钮条件证据。

## 9. 当前锁顺序与潜在死锁

当前实际锁关系如下（箭头表示“持有前者时获取后者”）：

```text
InstanceInstallLock（进程 ReentrantLock → 实例 .lock 文件锁）
  ├─> SharedLibraryTransaction / SharedLibraryLock（安装 materialize/commit）
  │     └─> PendingOptiFineMod 静态条纹锁（OptiFine NONE 发布；当前调用顺序）
  └─> SettingsStore.writeLock（Mod 更新/启停读取或提交目录状态）

FrontendServices.downloadChannelLock
  └─> DownloadTaskLifecycle 监视器（受管任务启动/状态读取）
      （终端回调经 Platform.runLater 交付；不在持有通道锁时进入后端工作体）
```

- `InstallationCoordinator.withInstallLocks` 先按实例 ID 排序获取实例锁，再进入共享库事务；`SharedLibraryTransaction` 在 materialize/commit 时获取共享库写锁。其显式检查阻止“已持有共享库写锁再追加实例锁”的反向获取。
- `ModToggleTransaction`/`ModUpdateTransaction` 在实例锁内部调用 `SettingsService`，形成实例锁 → `SettingsStore.writeLock`；`SettingsStore` 不会反向获取实例锁。
- `ModService.download` 在实例锁内执行 HTTP 下载和发布；`DownloadListener` 进度回调在实例锁仍被持有时执行。当前前端 listener 只做遥测，不重入后端；公共 API 调用方必须注意回调在锁内，不能假设无锁。实例锁对同一线程可重入，但跨实例回调顺序仍可能产生等待。
- `PendingOptiFineMod` 条纹锁当前在 `OptiFineInstaller` 的共享库 materialize 之后获取；没有观察到反向获取。若 R7-B 新增目录锁，必须重新固定全局顺序，建议为“实例锁 → 目录锁 → 共享库锁 → 设置锁”，并在 OptiFine 路径调整发布时机，避免形成 shared-library → directory 与 directory → shared-library 双向边。
- 当前未发现由既有锁形成的实际 ABBA 死锁；潜在风险是未来新增目录锁与 OptiFine/安装/配置锁顺序不一致，以及 `InstanceInstallLock.PROCESS_LOCKS` 只增不删的内存登记增长（现有技术债）。

## 10. 文件读取与写入一致性边界

- `InstanceInspector.inspectInstance` 不持有实例锁；它先通过 `configuredDisabledModsForDirectory` 读取配置，再扫描目录。配置读取与文件扫描不是同一快照。
- `ModUpdateTransaction` 在下载期间创建 `mods/.caml-mod-update-*` staging 目录；`scanMods` 只纳入普通文件，因而不列出 staging 目录本身，但 `Files.list` 或外部观察者可看到目录。
- 异名更新发布顺序为 `AtomicFiles.createOnly(target)` → 确认发布身份 → `Files.delete(oldSource)` → 配置提交。`createOnly` 后、删除旧源前，扫描可同时看到新旧文件；删除旧源后、配置提交前，文件已切换而快照仍是旧键（T26 实测）。
- 同路径替换使用 `AtomicFiles.replace`，`FileDownloader` 普通下载使用目标同目录 `.part` 加替换；`.part` 不是 `.jar`，通常被扫描忽略，但同目录其他写入者仍可见并可能与普通下载自己的 `.part` 竞争。
- 页面 `modUpdateGeneration` 只防止更新成功后的旧扫描结果回写 UI；它不是文件/配置读取快照机制。T26 的中间视图应作为读取一致性边界记录，而不是直接等同于数据损坏；若未来要求扫描强一致，需要在 R7-C 设计读锁或原子快照，并避免读锁跨网络。

## 11. 方案 A–E 对比

评分列含义：`是` 表示满足，`否` 表示不满足，`部分` 表示取决于实现或存在残余问题。方案 D 是“无目录锁，仅下载/提交分离”，用于说明分离本身不足以修复 T15；推荐组合见方案 E。

| 标准 | A 全局 Mod 写锁 | B 实际目录级互斥 | C 目录+基础文件名组合锁 | D 下载/提交分离（无目录锁） | E 目录级互斥 + 提交前复核 |
|---|---|---|---|---|---|
| 1. 解决 T15 配置启用被覆盖 | 是（若全入口接入） | 是 | 是 | 否（A 仍可覆盖 B 状态） | **是** |
| 2. 保护普通 Mod 下载 | 是（需接入 `ModService`） | 是（需接入 `ModService`） | 是（需接入） | 否 | 是（MOD 纳入目录锁） |
| 3. 保护物理改名 | 是 | 是 | 是（需锁旧/新名） | 部分 | 是 |
| 4. 保护同名与异名更新 | 是 | 是 | 是（多键） | 否 | 是 |
| 5. 多资源锁排序 | 不需要（单全局键） | 单目录，无需多键 | 需要旧/新名排序，复杂度高 | 无锁 | 单目录；未来多目录需排序 |
| 6. 保留不同 FULL 实例并行 | 否（全局串行） | 是 | 是 | 是 | 是 |
| 7. 允许同目录不同文件并行 | 否 | 否 | 是 | 是（但无保护） | 否（R7-B 先目录级） |
| 8. 长期占用网络下载时间 | 是（若覆盖整事务） | 可按提交锁避免 | 可提交锁避免 | 否 | 更新否；普通 MOD 下载需单独处理 `.part` |
| 9. 支持中断等待 | 可（ReentrantLock/IO） | 可 | 多键等待更复杂 | 不适用 | 可（tryLock + 令牌检查） |
| 10. 支持同线程重入 | 可 | 可 | 需按排序键重入 | 不适用 | 可（同目录可重入） |
| 11. 新锁顺序反转风险 | 低 | 低-中 | 高（多资源交叉改名） | 无 | 需固定实例→目录→共享库→配置顺序 |
| 12. 锁登记表内存泄漏 | 单全局风险小 | 需引用计数清理 | 需逐键清理 | 无 | 需引用计数/关闭清理 |
| 13. 未创建 mods 目录时稳定身份 | 可 | 可（路径键） | 可（路径键） | 不适用 | 可（路径键，不创建目录） |
| 14. 跨 Backend 进程内协调 | 可（静态全局） | 可（静态目录表） | 可 | 否 | 可 |
| 15. 跨进程文件锁 | 可加单一文件锁 | 可加目录哈希文件锁 | 多键文件锁复杂 | 否 | 可选（同一 `.caml-locks` 根） |
| 16. 改变公共 API | 否（可内部） | 否 | 否 | 否 | 否 |
| 17. 影响安装事务 | 高（所有安装串行） | 需 OptiFine 等接入 | 高 | 低但无保护 | 需 OptiFine 接入，其他安装影响小 |
| 18. 影响目录状态迁移 | 小 | 小 | 小 | 小 | 小 |
| 19. 适配未来通用调度器 | 差（全局瓶颈） | 好 | 最好但复杂 | 差 | 好（目录资源身份清晰） |
| 20. 实现与维护复杂度 | 低 | 中 | 高 | 低但错误仍在 | 中-高（可控） |

推荐 **方案 E**。方案 A 不能保留不同 FULL 实例的独立并行；方案 B 单独使用若持有网络下载阶段会造成长时间目录阻塞，且未处理下载期间配置变化；方案 C 在多资源、旧/新名和交叉改名上复杂度高，不适合作为 R7-B 第一步；方案 D 只缩短持锁时间，不能修复 T15/T20/T21。

## 12. 推荐方案及理由

推荐将 R7-B 设计为“目录级互斥 + 提交前复核”（方案 E）：

- 以实际规范化绝对 `modsDirectory` 作为目录资源身份；实例锁继续负责实例身份，目录锁负责共享物理目录。
- 新目录锁只覆盖 Mod 目录的资源事务：更新在下载阶段释放目录锁，提交阶段获取目录锁并重新读取有效配置状态、复核源/目标和身份；启停在整个文件/配置操作期间持目录锁；普通 MOD 下载纳入同一目录锁（当前实现可直接保护整个下载或在 R7-C 将 `.part` 移出共享目录后再缩短持锁）。
- 改动保守、可验证：T15-C 在提交阶段发现配置状态变化时不应继续使用旧 `wasDisabled`；推荐拒绝并保留旧状态/旧文件，让用户重试，避免静默改写目标或覆盖显式状态。

R7-B 建议设计对任务书问题的回答：

1. **资源锁归属**：由后端内部协作组件拥有（建议 `instance.install` 或 `mod` 层的 `ModDirectoryLock`/`ModDirectoryLocks`，由 `CAMLBackend`/`BackendInstances`/`ModService` 注入或共享静态注册表），不新增公开 facade API。
2. **身份粒度**：使用规范化绝对 `modsDirectory` 路径键；不以调用方 `instanceKey` 或前端 `ModUpdateKey` 代替。目录不存在时路径键仍可用；不以 `toRealPath()` 作为唯一键，避免缺失目录和不必要的文件系统解析。
3. **与实例锁顺序**：先获取 `InstanceInstallLock`，再获取 `ModDirectoryLock`；例如 `InstanceInstallLock -> ModDirectoryLock -> SharedLibraryLock -> SettingsStore.writeLock`。同一事务不能先拿目录锁再拿实例锁。
4. **配置锁位置**：`SettingsStore.writeLock` 保持最内层，只在读取有效状态、重读快照和 `replaceModStateForDirectory` 的短临界区持有；不得为等待配置锁而先持有更外层锁的反向路径。
5. **HTTP/TCP 下载阶段**：Mod 更新不持有目录锁进行 HTTP 下载，避免把网络时间变成共享目录阻塞；下载前记录源/目标/状态快照，提交前在目录锁下复核。
6. **启停无物理移动**：仍必须获取目录锁，因为无移动分支仍写入显式状态；否则可重现 T15-C 的配置覆盖。
7. **普通 downloadMod**：是；`BackendDownloads.downloadMod` 经 `ModService.download` 写 MOD 目录时纳入同一目录锁。
8. **`ContentType.MOD`**：是；`ModService.downloadInternal` 对 `ModContentType.MOD` 接入目录锁。`SHADER`、`RESOURCE_PACK`、`WORLD` 写不同目录，R7-B 不因 Mod 目录锁全局串行。
9. **扫描/图标读锁**：R7-B 核心不强制共享读锁；读写一致性要求与损坏保护要分开。若产品要求扫描不得看见中间状态，R7-C 可增加目录共享读锁，但读取临界区不得跨网络/元数据请求。
10. **整合包强制 FULL**：先按 `InstanceLayout`/`GameDataLayout.effectiveIsolation` 计算实际目录，再取该目录锁；当前 Modpack 写新建实例 staging/版本目录，通常不与既有 NONE root `mods` 共享；marker 强制 FULL 不得被跳过。
11. **同线程嵌套**：目录锁采用 `ReentrantLock` 加线程本地持有计数；同一线程同目录可重入，不同目录必须按规范化路径排序、去重后获取；不得持有一把目录锁等待另一把。
12. **等待时取消**：使用可中断的限时 `tryLock`，在等待循环中检查 `DownloadCancellationToken`；物理中断仍传播 `InterruptedException`。当前 `InstanceInstallLock.acquire` 不感知 token，token 取消不能中断其等待（T27）；R7-B 至少为目录锁提供 token 感知接口，并评估给实例锁增加内部 token 重载。
13. **未创建 mods 目录**：目录锁注册表以规范化路径字符串为键，不为了加锁创建 `mods`；不要把锁文件放到尚未存在的 `mods` 内部。若需要跨进程锁，使用已有的 `<game>/versions/.caml-locks` 或明确存在的锁根。
14. **登记表不无限增长**：使用引用计数的 `LockEntry`；获取时在注册表锁下增加持有/等待计数，关闭时减少；只有计数归零且没有等待者时才移除。不能仅使用无清理的 `computeIfAbsent`（现有 `InstanceInstallLock.PROCESS_LOCKS` 的登记增长属于技术债）。
15. **迟到 close**：每个 `Handle` 只释放自己的持有计数；注册表移除必须同时比较 entry 身份与计数。不得让迟到关闭删除其他线程刚创建/正在等待的锁；重复 close 必须幂等，不能重复解锁。
16. **跨进程协调**：`SingleInstanceLock` 只按 `dataDirectory` 协调正常启动器；`InstanceInstallLock` 的文件锁按实例，不覆盖两个不同 NONE 实例。若要求跨进程（含不同 dataDirectory 指向同一 gameDirectory）的共享目录互斥，应在 R7-B/R7-C 增加基于同一稳定锁根的文件锁；若 R7-B 仅实现进程内锁，必须明确跨进程仍是剩余风险，不能宣称完整物理互斥。
17. **兼容 InstanceInstallLock**：保留其现有实例身份、可重入和文件锁语义，不替换；目录锁是附加层级。同实例先由实例锁串行，跨实例 NONE 才由目录锁补齐；同一线程重复获取实例锁仍可重入。
18. **外部进程 TOCTOU**：目录锁只约束遵守协议的进程内路径；外部进程仍可在锁外替换文件。继续依赖 `fileKey`、大小、SHA-256、`AtomicFiles.createOnly`/`replace` 和所有权复核；符号链接/挂载点/大小写别名不是 normalize 能解决的，需在 R7-C 明确支持边界。
19. **配置变化但文件身份未变化**：在目录锁下重新读取 `configuredDisabledModsForDirectory`；若与下载前快照不一致，推荐拒绝提交并要求重试，不能继续使用旧 `wasDisabled`；仅幂等相同状态可视为无变化。若目标名或禁用后缀因此变化，不静默切换目标。目标显式状态冲突继续按 `replaceModStateForDirectory` 抛出并由现有回滚处理。
20. **保持配置失败回滚语义**：保留 `ModToggleTransaction` 的文件移动/身份凭据回滚和 `ModUpdateTransaction` 的 `cleanupStaging=false`、目标所有权检查、旧源恢复与不完整回滚保留 staging；目录锁必须覆盖提交尝试并在所有异常路径 `finally` 释放。配置锁始终位于文件提交之后的短临界区，配置失败仍回滚文件。

## 13. R7-B 建议修改文件与方法

建议的最小修改范围（仅建议，本轮未实现）：

1. 新增后端内部目录锁类型（例如 `CAMLBackend/.../instance/install/ModDirectoryLock.java`），提供：
   - `acquire(Path modsDirectory, Duration timeout)` 与可选 `DownloadCancellationToken` 重载；
   - 规范化路径键、进程内引用计数登记、可重入持有计数、迟到关闭安全；
   - 可选的文件锁适配层（若 R7-B 纳入跨进程范围）。
2. `BackendInstances.java`：
   - `setModDisabled`/`setModDisabledLocked`：在实例锁后、`ModToggleTransaction.execute` 前获取实际 `modsDirectory` 的目录锁，并覆盖无移动配置写入；
   - `updateInstanceMod`/`updateInstanceModLocked`：传递目录锁/复核回调，确保提交阶段重新读取有效状态、源、目标；
   - `inspectInstance`/`checkInstanceModUpdates`：R7-B 默认保持只读、不加读锁，记录 T26 边界；如 R7-C 要求强一致再加共享读锁。
3. `ModUpdateTransaction.java`：
   - `execute`、`resolveUpdateSource`、`validateUpdateTarget`、`verifyUpdateSourceUnchanged`、`persist` 回调：保存下载前状态快照，提交时在目录锁内重新读取 `ConfiguredDisabled` 并复核；状态变化时拒绝提交，保持现有回滚和 staging 规则。
4. `ModToggleTransaction.java`：
   - `execute` 的候选解析、无移动持久化分支和移动/回滚分支统一由目录锁保护；保留现有硬链接身份凭据、`AtomicFiles.createOnly` 与保守拒绝。
5. `ModService.java`：
   - `downloadInternal` 对 `ModContentType.MOD` 接入同一目录锁（先保护发布；若保留当前 `.part` 命名，则保护 `.part` 冲突窗口）；其他内容类型不因 Mod 目录锁全局串行。
6. `OptiFineInstaller.java` / `PendingOptiFineMod.java`（建议同一阶段接入，否则保留明确缺口）：
   - NONE 模式写共享 root `mods` 时使用同一目录锁；把目录锁放在共享库 materialize/commit 之前或按固定顺序获取，避免新增反向锁顺序；保留现有 OptiFine 冲突与回滚所有权语义。
7. `ModpackInstaller.java`：
   - 当前不写既有共享 root `mods`（只写新实例 staging/版本目录），R7-B 通常无需接入目录锁；若未来允许写既有目录再接入。
8. `InstanceInstallLock.java`（可选但推荐在 R7-B 评估）：
   - 保持实例身份与文件锁不变；增加内部 token 感知等待或在调用层明确 token 取消不能中断锁等待的边界，避免 T27 的等待语义被误认为可立即取消。
9. `SettingsService.java` / `ModStateSettingsRepository.java`：
   - 不改变属性名和配置格式；提供目录锁内可复用的有效状态读取/替换调用，保持 `SettingsStore.writeLock` 为最内层。

## 14. R7-C 建议验收矩阵

| 验收项 | 建议场景 | 预期 |
|---|---|---|
| R7-C-T15 | 重跑 T15-A/B/C，特别检查 A 下载期间 B 启用 | 不再出现 A 成功且覆盖 B ENABLED；提交前拒绝或按明确线性化规则处理，最终文件与快照一致 |
| R7-C-T16 | 同实例更新 vs 启停 | 实例锁仍串行，启停不能在更新中越过；无死锁 |
| R7-C-T17 | 两个 NONE：A 更新期间 B 改名禁用 | B 等目录锁或在 A 提交前完成；A 提交前复核拒绝，文件/配置一致 |
| R7-C-T18 | 两个 NONE：同源异目标交叉更新 | 两者可进入下载，但提交串行；失败方明确拒绝且无错误删除 |
| R7-C-T19 | 两个 NONE：异源同目标更新 | 目录锁保证一次提交；失败方保留源文件并报告目标冲突 |
| R7-C-T20 | 两个 NONE：更新 vs 普通 `downloadMod(MOD)` | 两者共享目录锁；不出现无提示覆盖，发布顺序可复现 |
| R7-C-T21 | 两个 NONE：同目标/相反目标启停 | 同目标或相反目标最终物理后缀与快照一致；相同目标可明确失败或幂等成功 |
| R7-C-T22 | 两个 NONE：不同目标更新 | 目录锁串行化提交但不破坏两个文件/两个状态；评估持锁性能 |
| R7-C-T23 | 两个 FULL：同名不同目录 | 两个 FULL 实例仍可并行，不因目录锁全局串行 |
| R7-C-T24 | NONE 与 Modpack 强制 FULL | 实际目录不同，不产生额外阻塞；若整合包接入则验证锁身份 |
| R7-C-T25 | 等价 `..`/`.` 路径 | 目录锁、实例锁、状态键使用同一规范化路径 |
| R7-C-T26 | 更新中扫描/检查 | 明确读取一致性契约；若保留无读锁，记录中间视图；若增加读锁，保证不跨网络且无饥饿 |
| R7-C-T27 | 等待目录锁/实例锁时取消与中断 | token 取消可及时退出等待（或明确记录实例锁残余）；物理中断可靠；不泄漏锁 |
| R7-C-T28 | 失败后合法重试 | 失败释放目录/实例/配置锁，后继任务可执行 |
| R7-C-T29 | 真实前端页面双实例操作 | 至少覆盖 A 更新、关闭 A 页面、B 页面启停/更新；按钮不绕过后端目录锁 |
| R7-C-T30 | 两个 SettingsService 夹具 | 明确独立 writeLock 边界；生产单实例保护不被测试绕过；若要求跨 Backend 配置并发需单独设计 |
| R7-C-平台 | 符号链接、硬链接、大小写、Windows 路径 | 记录每个平台能力；不得以 Linux normalize 结果冒充全平台物理身份 |
| R7-C-锁登记 | 大量不同目录重复获取/释放 | 注册表条目归零清理，无无限增长、无迟到 close 误删 |
| R7-C-OptiFine | NONE OptiFine 发布 vs Mod 更新/启停 | 若纳入 R7-B，与普通 Mod 写入互斥；若延后，明确未覆盖风险 |

所有新测试应使用真实 `@TempDir`、真实 Backend 公共 API、本地回环 HTTP、合法 SHA-1 和确定性屏障；不得使用 `Thread.sleep`、永久跳过、真实游戏目录或正式仓库故障开关。

## 15. 未验证事项与后续技术债

- 未在 Windows/macOS 实机验证大小写不敏感文件系统、符号链接/目录联接、挂载点别名和盘符大小写；T09/T11 的 Linux 结果不能外推为完整物理身份解析。
- T11 只验证了 Linux 临时目录符号链接；未验证 Windows junction、网络文件系统和跨卷移动。
- T21/T26 需要隔离副本插桩才能确定性复现交错窗口，结果明确标注为插桩实验；正式仓库无钩子残留。
- T29 未执行真实 JavaFX 页面自动化实验，仅以正式调用链、执行器、`ModUpdateKey` 和按钮条件作静态推导。
- T30 未通过关闭/绕过 `SingleInstanceLock` 构造生产场景；仅以 `SettingsStore` 实例字段、`SettingsService` 构造器和 `CAMLBackend.start()` 单实例保护作静态推导。
- 未验证两个不同 dataDirectory/进程共享同一 gameDirectory 的跨进程文件锁；当前 `InstanceInstallLock` 文件锁按实例，不能覆盖两个 NONE 实例。
- 未验证外部进程在锁外替换文件造成的 TOCTOU；目录内锁不能消除该风险。
- 未实施任何 R7-B 资源锁、通用下载调度器或自动历史迁移；本审计只提供建议。
- 现有技术债：`InstanceInstallLock.PROCESS_LOCKS` 使用静态 `ConcurrentHashMap` 登记且没有回收；若未来目录锁沿用该模式而不使用引用计数，可能同样增长。`ModService` 普通 `ModContentType.MOD` 下载仍使用目标同目录 `.part`，与同目录其他写入者共享临时文件命名空间。
- 本轮正式仓库定向回归实际执行：`CAMLBackend` 7 个指定测试类合计 351 tests / 0 failures / 0 errors / 16 skipped（16 项为 `ModToggleTransactionTest` 既有 `fileKey` 不可用假设）；`CAMLFront` 3 个指定测试类合计 46 tests / 0 failures / 0 errors / 0 skipped。本轮未重跑全量测试。

## R7-C 最终验收与问题闭环

> 验收日期：2026-12-31；实际基线：`e4b8b5bb89ea41b9c64a2083db52082b484a9066`（PR #403，分支
> `namelessgod2008`）。以上 R7-A 审计内容保留为历史记录；本节记录 R7-B1、R7-B2、R7-B3 落地后的当前
> 生产事实、R7-C 验收结果与剩余边界。本轮只在 Linux x86_64 / JDK 25 实际执行测试，未重跑 Windows CI、
> 未运行真实客户端 Smoke。

### 阶段关系

```text
R7-A（只读审计与隔离复现）
  → R7-B1（ModDirectoryLock、Mod 启停与更新互斥）
  → R7-B2（普通 MOD 下载事务接入共享目录锁、fileKey/硬链接退出与清理加固）
  → R7-B3（OptiFine NONE 共享发布与回滚接入 ModDirectoryLock）
  → R7-C（最终验收、直接竞争测试、JavaFX 双实例页面、文档收尾）
```

R7-A 的 T15 核心并发缺陷已在 R7-B1 关闭；T16–T30 的历史问题在本节逐项给出当前证据。原始审计中
“R7 未实施、仅建议”的结论已被 R7-B 生产实现取代，但原始失败证据和历史边界不删除。

### 四条正式写入链路

| 链路 | 实际调用链 | 目录锁获取点 | 目录锁释放点 | 网络阶段 | 提交/回滚阶段 |
|---|---|---|---|---|---|
| Mod 启停 | `BackendInstances.setModDisabled` → `ModToggleTransaction.execute` | 外层 `InstanceInstallLock` 内、解析实际 `modsDirectory` 后 | 文件移动/配置写入或回滚完成后的 try-with-resources 退出 | 无网络 | 候选解析、无移动配置提交、物理移动、配置提交及失败回滚均在目录锁内 |
| Mod 更新 | `BackendInstances.updateInstanceMod` → `ModUpdateTransaction.execute` | 预检一次、下载完成后提交前再次获取 | 预检结束释放；提交/回滚结束释放 | 只持实例锁，释放目录锁执行 `ModService.downloadTo` | 下载后重读有效禁用状态、复核源/目标/身份、发布、配置提交与回滚均在目录锁内 |
| 普通 MOD 下载 | `BackendDownloads.downloadMod`/`downloadContent(MOD)` → `ModService.downloadInternal` → `ModDownloadTransaction.execute` | 预检一次、下载完成后提交前再次获取 | 预检结束释放；提交目录锁释放后由外层 `finally` 执行暂存清理 | 只持实例锁，释放目录锁执行 HTTP | 提交目录锁内完成目标快照/身份凭据复核与发布；`prepareStaging` 内部失败清理在预检目录锁内执行，外层 `finally` 的 `cleanupStaging` 在提交目录锁释放后执行并依靠暂存目录/文件所有权复核保护；预检目录锁内检查目标与缓存并保存缓存命中结果，释放目录锁后调用进度监听器，再返回正式目标路径 |
| OptiFine 共享发布 | `OptiFineInstaller.completeInstallation` → `PendingOptiFineMod.acquirePublicationLock` / `publishIfNeeded` | 提交阶段、实例锁与共享库事务已建立之后、`materialize` 之前 | `finally` 中 `pending.close()` 回滚/保留完成后释放 | 下载与 installer 进程在进入提交阶段前完成，不持目录锁 | 共享库 materialize/verify、共享 Mod 发布、共享库 commit、`afterLibraryCommit`、版本提交、失败回滚均在目录锁内；FULL/Standalone/Legacy Forge/noop 不获取根 `mods` 锁 |

普通 MOD 下载的清理边界不能笼统归为锁内或锁外：`prepareStaging` 内部捕获失败后调用的
`cleanupStaging` 发生在预检目录锁内；`execute` 外层 `finally` 的 `cleanupStaging` 发生在提交目录锁
释放之后，依靠已有暂存目录及文件所有权复核保护清理，而不是继续持有目录锁。缓存命中同样不在目录锁内
直接返回：预检目录锁内检查目标和缓存并保存命中结果，释放目录锁后调用进度监听器，再返回正式目标路径；
该时序由 `ModDownloadTransactionTest#t42CacheHitProgressCallbackRunsWithoutDirectoryLock` 验证。

### 锁身份与固定顺序

- `ModDirectoryLock` 身份为 `modsDirectory.toAbsolutePath().normalize()`；同游戏两个 NONE 实例同锁，两个
  FULL 实例不同锁，NONE 与强制 FULL 整合包不同锁，含 `.`/`..` 的等价词法路径同锁；不同游戏目录不互相
  阻塞。注册表按引用计数回收，支持同线程重入、迟到关闭幂等、超时、物理中断与取消令牌感知等待。
- 当前固定顺序为：`InstanceInstallLock` → `ModDirectoryLock` →
  `SharedLibraryTransaction` 写锁 → `PendingOptiFineMod` 条纹锁；`SettingsStore.writeLock` 为最内层。
  未发现目录锁 → 实例锁、设置锁 → 目录锁、条纹锁 → 目录锁的实际反向依赖；OptiFine 在已持有共享库写锁
  时通过 `holdsWriteLock()` 检查快速拒绝再获取目录锁。
- `ModDirectoryLock` 不是跨进程锁，也不解析符号链接、挂载点或大小写别名；`ContentInstallTarget`/`ModUpdateKey` 与
  单线程 `downloadExecutor` 仍是前端业务身份/调度边界，不替代后端资源互斥。

### T15–T30 当前闭环

| 原编号 | 历史问题 | 当前保护机制 | 测试类及方法 | 实际结果 | 是否关闭 |
|---|---|---|---|---|---|
| T15 | 配置禁用与下载期间另一实例启用交错，更新覆盖 B 的 ENABLED | `ModUpdateTransaction` 提交前在目录锁下重读 `configuredDisabled` 并与下载前快照比较，变化即拒绝；源/目标/备份复核 | `SharedModDirectoryConcurrencyTest#s03`、`#s04`、`#s05`、`#s36`；`ManageInstancesModUpdateTest#c27`、`#c31` | 0 失败；B 成功、A 拒绝、文件/状态保持、重试继承 ENABLED、锁归零 | 是 |
| T16 | 同实例更新与启停越过 | `InstanceInstallLock` 仍按实例串行化，目录锁在实例锁内 | `SharedModDirectoryConcurrencyTest#s07` | 通过；启停在更新完成前不越过实例锁 | 是 |
| T17 | 两个 NONE 更新期间物理禁用改名 | 提交前目录锁下重读配置并复核源路径/身份 | `SharedModDirectoryConcurrencyTest#s06` | 通过；旧源禁用改名后更新拒绝且无残留 | 是 |
| T18 | 两个 NONE 同源异目标交叉更新 | 提交目录锁串行化、`createOnly` 与所有权回滚 | `SharedModDirectoryConcurrencyTest#s08`（A/B 双向各一轮） | 通过；单一提交者，失败方不删除胜者目标 | 是 |
| T19 | 两个 NONE 异源同目标交叉更新 | 目录锁下目标冲突复核与 `createOnly` | `SharedModDirectoryConcurrencyTest#s09`（A/B 双向各一轮） | 通过；失败方保留源文件，胜者结果与返回路径一致 | 是 |
| T20 | 更新与普通 MOD 下载竞争 | 两事务共享 `ModDirectoryLock`，目标快照/身份复核 | `SharedModDownloadConcurrencyTest#c01`、`#c02`、`#c09`；`OptiFineSharedModConcurrencyTest#c23`、`#c24` | 通过；无提示覆盖被拒绝 | 是 |
| T21 | 两个 NONE 同时/反向启停 | 启停事务统一获取目录锁，`AtomicFiles.createOnly` + 身份凭据回滚 | `SharedModDirectoryConcurrencyTest#s13`、`#s14`、`#s15` | 通过；同目标/相反目标最终物理后缀与快照一致 | 是 |
| T22 | 同目录不同目标更新 | 下载可并行进入，提交由目录锁串行化 | `SharedModDirectoryConcurrencyTest#s10` | 通过；两文件及快照均正确 | 是 |
| T23 | 两个 FULL 实例同名文件 | 目录锁身份按实际目录，FULL 实例各自加锁 | `SharedModDirectoryConcurrencyTest#s11`；`SharedModDownloadConcurrencyTest#c11`；`ManageInstancesModUpdateTest#c32` | 通过；互不阻塞、文件/状态独立 | 是 |
| T24 | NONE 与整合包强制 FULL | `effectiveIsolation` 强制 FULL，锁身份不同 | `SharedModDirectoryConcurrencyTest#s12`；`SharedModDownloadConcurrencyTest#c12` | 通过；根 mods 与版本 mods 无额外阻塞 | 是 |
| T25 | 等价 `.`/`..` 路径 | `toAbsolutePath().normalize()` 作为目录锁/状态/实例键 | `ModDirectoryLockTest#l03`；`SharedModDirectoryConcurrencyTest#s34`；`OptiFineSharedModConcurrencyTest#o02AndO03...` | 通过；词法等价路径共享同一锁 | 是 |
| T26 | 更新中扫描一致性 | 保留无共享读锁；扫描忽略 staging 目录，提交中间状态不保证强一致 | `SharedModDirectoryConcurrencyTest#s36`；仓库外 C35 插桩实验 | 通过（按明确边界关闭）；扫描不变更文件或配置，可观察中间视图 | 是（保留边界） |
| T27 | 等目录锁/实例锁取消与中断 | 目录锁支持 token/中断；实例锁只支持物理中断，token 取消需等释放后再检查 | `ModDirectoryLockTest#l12`–`#l15`；`SharedModDirectoryConcurrencyTest#s27`–`#s29`；`OptiFineSharedModConcurrencyTest#o36`、`#o37`；`ModResourceLockIntegrationTest#c41*` | 通过；目录锁行为精确，实例锁边界已记录 | 是（保留边界） |
| T28 | 失败后合法重试 | 失败路径释放目录/实例/配置锁并清理正常 staging | `SharedModDirectoryConcurrencyTest#s04`、`#s30`；`SharedModDownloadConcurrencyTest#c14`；`OptiFineSharedModConcurrencyTest#o25` | 通过；失败后可重试且无累积残留 | 是 |
| T29 | 真实 JavaFX 双实例页面操作 | 管理页真实按钮/受管任务/Backend/本地 HTTP；页面关闭仅解除观察 | `ManageInstancesModUpdateTest#c27`–`#c33` | 通过；A 关闭不取消任务，B 启停/更新按真实链路竞争 | 是 |
| T30 | 独立 `SettingsService` 边界 | 每个 `SettingsService` 独立 `SettingsStore` 与 `writeLock`；正常生产由 `SingleInstanceLock` 限制数据目录 | `ModResourceLockIntegrationTest#c36...`；`SettingsStoreStrictTest#t58`、`#t74`–`#t76`；`BackendSingleInstanceTest` | 通过；不把独立锁描述为共享 | 是（保留边界） |

### OptiFine 直接竞争与取消证据

- `OptiFineSharedModConcurrencyTest#c17`、`#c18`：OptiFine 在 `afterLibraryCommit` 持锁时，真实
  `updateInstanceMod` 在预检阶段登记目录锁等待且 HTTP 请求数为 0；安装成功/失败回滚完成后 B 才继续。
  C18 保留原异常对象，回滚发生在目录锁释放前，B 的 `new.jar` 合法成功。
- `#c19`、`#c20`：OptiFine 持锁/失败回滚期间，真实 `BackendDownloads.downloadMod` 等待同一目录锁，
  HTTP 请求数为 0；回滚后 B 的独立 `other.jar` 成功且不误删 OptiFine 文件。
- `#c21`、`#c22`：普通下载与 Mod 更新在 HTTP 阶段目录锁引用为 0，OptiFine 可在其网络暂停期间完成发布；
  下载/更新恢复后不因无关 OptiFine 文件失败。
- `#c23`、`#c24`：OptiFine 在下载/更新网络暂停期间抢先发布同名目标，普通下载和更新均在提交前复核拒绝，
  保留 OptiFine 文件与旧源状态，无 staging/凭据残留。
- `ManageInstancesModUpdateTest#c32`：两个 FULL 实例各自使用独立的实际 `mods` 目录；B 页面执行的是禁用
  （`old.jar → old.jar.disabled`），不是启用，且不被 A 正在进行的更新阻塞；两边的文件与显式状态保持独立。
- C25/C26（仓库外隔离副本）：在 `acquirePublicationLock` 后、立即 `token.throwIfCancelled()` 前插入确定性
  暂停点；token 取消后工作线程抛出 `InterruptedException`，`materialize` 调用计数保持 0，目标/版本未发布，
  `afterLibraryCommit` 未执行，临时文件清理、目录锁归零；仅删除该立即检查的变异使 `materialize` 调用计数
  变为 1，测试识别回归。正式仓库无任何暂停钩子。

### 读取一致性、取消与平台边界

- 读取一致性：`InstanceInspector`/`inspectInstance` 不获取共享读锁；`SharedModDirectoryConcurrencyTest#s36`
  在更新 HTTP 暂停时扫描只看到旧 Mod、不列出 `.caml-mod-update-*` 或临时文件；隔离副本 C35 在异名更新
  `createOnly` 后/删除旧源前和删除旧源后/配置提交前分别执行真实扫描，分别观察 `[old.jar, new.jar.disabled]`
  与 `[new.jar.disabled]`，扫描前后目录条目与 `settings.properties` 字节未变化；最终配置与文件一致。
- 取消/中断：目录锁 `acquire` 在仅 `token.cancel()` 时无需物理中断即可退出，物理中断保留线程中断标志；
  超时、迟到旧句柄关闭不得破坏新锁代。实例锁 `InstanceInstallLock` 仍不支持 token 感知等待，仅物理中断
  可立即唤醒；释放实例锁后调用方会再次检查 token，C41 测试确认不会进入 HTTP。`ModToggleTransaction` /
  `ModUpdateTransaction` 在已有实例锁外层进入目录锁，未扩大网络阶段锁范围。
- 平台能力：Linux 当前提供真实 `fileKey`、硬链接、符号链接和大小写敏感路径；Windows 大小写不敏感断言
  已由 `e4b8b5b`（PR #403）修正为实际目录条目精确比较，但本轮未在 Windows 实机重跑。fileKey 缺失、
  硬链接不可用和大小写敏感能力相关的既有条件跳过保持原有严格假设，不新增永久跳过；仓库外环境 B–F
  仅用于覆盖当前 Linux 无法自然构造的路径，不等同于真实 Windows CI。

### 剩余限制与后续路线

- 已接受边界：不提供跨 JVM/跨进程共享 Mod 文件锁；不解析完整符号链接、挂载点与大小写别名；不提供强一致
  读取快照；不同 `SettingsService` 的 `writeLock` 不共享；外部进程在最终复核和系统调用之间的 TOCTOU
  窗口仍在；未运行真实客户端 Smoke。
- R7-C 未发现新的生产阻断缺陷，未修改 `src/main`；验收结论为 R7 可在“同 JVM、规范化目录范围”关闭。
  下一阶段建议进入 CAMLdebt A04（公开兼容下载入口收拢到受管任务），随后 A05 清理确认无生产调用的
  `DownloadTaskRunner.start`/`Start`；本轮不开始 A04、A05 或 P0-4.3。
