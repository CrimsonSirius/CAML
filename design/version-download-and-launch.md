# CAML 版本下载、安装与启动链路

> 最后核对：2027-01-01。
> 未实现能力见 [roadmap.md](roadmap.md)。

## 1. 范围

覆盖官方清单、单版本 JSON、原版/加载器安装、资源与 natives、classpath、参数、进程和退出。
内容搜索本身见 [architecture.md](architecture.md) 与 [ui.md](ui.md)。

## 2. 上游地址与下载源

- 官方清单：`https://piston-meta.mojang.com/mc/game/version_manifest_v2.json`。
- 官方资源：`https://resources.download.minecraft.net/`。
- 镜像：BMCLAPI；候选顺序由 `DownloadSource` 决定。
- 下载源模式：`OFFICIAL`、`MIRROR`、`CUSTOM`，默认 `OFFICIAL`。
- 官方模式按“官方 → 镜像”排序回退；只有用户显式选择 `MIRROR` 时才按“镜像 → 官方”排序。
- 自定义根地址只校验 scheme/host；非法地址回退官方优先链路。
- 自定义源比较会去除空白并忽略合法地址末尾的一个斜杠，避免等价地址触发无意义的来源版本递增；配置值仍保留用户输入。

### 2.1 请求级策略快照

- 每个 `CAMLBackend` 持有一个 `DownloadPolicyStore`；完整策略由不可变 `DownloadPolicy` 表示，
  与来源快照一起发布为 `DownloadTaskSnapshot`。只有来源模式或规范化自定义地址变化时才推进
  `sourceRevision`，修改并发度或解压限制复用原来源快照和代次。
- 捕获时机（正式 Facade）：`BackendDownloads`、`BackendLaunch` 的正式任务入口在任务提交时
  捕获完整 `DownloadTaskSnapshot`；显式快照链路中的嵌套安装、下载、查询和启动准备继续复用同一
  任务快照，不得在客户端、资源、Loader、整合包内容等后续阶段再次读取 `DownloadPolicyStore`
  或 `SettingsService`。
- 捕获时机（`VersionInstaller` 兼容入口）：旧入口在入口处冻结清单、普通下载计划和资源下载计划
  各自注入的来源快照与默认并发度；共享同一个 Provider 的组件复用同一次捕获，独立注入的
  Provider 保持各自来源；旧清单缓存继续使用调用方指定的精确文件路径。
- 捕获时机（其他底层组件兼容入口）：仅保证冻结其自身负责的默认参数，不保证跨组件的完整任务级
  来源隔离。直接调用旧 `ModpackInstaller.install` 时，归档限制与内容并发度在整合包安装入口冻结，
  嵌套 Loader 与原版安装的来源可能到进入对应子安装器时才捕获。需要完整任务级策略隔离的调用方
  必须使用正式 Facade 或显式 `DownloadTaskSnapshot` 重载。
- 生效时机：设置持久化成功后发布新策略，只影响之后捕获的新任务；正在运行、排队或自动重试的
  任务继续使用原并发度、解压上限和来源顺序。手动重试会创建新任务并捕获当前策略。
- 启动会话：`LaunchSessionViewModel` 在会话建立时绑定快照，Java 预检、警告后继续与实际启动
  使用同一快照；新会话使用新快照。
- 不适用范围：纯 Mod 显式 URL 下载、图标、账号、Java 运行时包、更新检查以及使用显式 URL 与
  哈希的 Mod 更新不使用这份下载策略，不因设置变化重读来源。

## 3. 版本清单与版本 JSON

- `VersionManifestService` 支持内存缓存、磁盘缓存、候选源回退和重定向。
- 版本 JSON 按原始响应字节校验 SHA-1；清单条目缺少 SHA-1 时失败关闭。
- 版本 JSON 下载后先校验再解析，禁止先解码再重编码。
- 磁盘缓存写入使用同目录临时文件 + 移动。
- 磁盘清单缓存按来源模式与规范化自定义地址的 SHA-256 摘要分目录（官方、镜像、自定义源），
  使用请求写入序号保护，不使用进程内 `sourceRevision` 作为目录名；旧单文件缓存仅作默认官方
  模式的离线兼容读取。旧 `VersionInstaller` 直接入口继续使用调用方指定的精确缓存路径，不切换
  到来源目录；后发且失败的请求不会阻塞较早成功的请求落盘。
- 版本清单内存缓存同时核对 `sourceRevision`、来源对象身份与请求发布序号；同一来源的旧请求
  晚到不得覆盖更新的内存缓存。Loader 内存缓存按 `(kind, gameVersion, sourceRevision)` 分键，
  并为同键写入保存成功序号；不同 Loader 类型或游戏版本互不阻塞。

## 4. `inheritsFrom` 与元数据合并

`ManifestResolver`：

- 递归解析父版本，检测循环和缺失父版本；
- `arguments.jvm` 父在前、子在后；
- `arguments.game` 父在前、子在后；
- `libraries` 子在前、父在后；
- `jar`/`assetIndex`/`downloads`/`logging` 等按子优先、父回退合并；
- 最终 `id` 由安装调用链改为实例目录名。
本地父版本链读取统一经过 `VersionInheritanceResolver`；安装保持缺父/循环失败，实例环境
探测保持缺父回退、循环停止的宽容语义。

## 5. 安装入口

- `BackendDownloads.installVersion`：原版/本地/loader 复用入口。
- Fabric/Quilt：元数据 profile → staging → loader 库暂存 → 短时共享库写事务 → 校验 → 发布。
- Forge/NeoForge：installer 归档 → installer 子进程 → 版本 staging → 短时共享库写事务
  → 校验 → 发布。
- OptiFine：无哈希确认 → 官方 installer 下载与执行（工具 Java 17+）→ 独立安装使用生成的版本
  配置构造实例 Profile，并把本地生成库绑定到 `optifine-standalone/`；Forge 组合在 Forge 安装
  后合并清单，旧版 Forge 将变换后的补丁库放入 `optifine-forge/`。历史 `optifine/` 目录不改写，
  避免影响升级前已安装的 Forge 实例。现代 Forge 的 OptiFine mod 只发布到当前实例的游戏数据
  目录：FULL 直接写入版本 staging 的 `mods/`，随版本目录一起提交；NONE 先复制到游戏根目录
  同文件系统的临时文件，在 `OptiFineInstaller` 最后一次取消检查后按原子只创建语义发布到共享
  `mods/`，不会同时写入两个运行目录。
- Modpack：隐藏 staging → loader 库暂存 → overrides/文件 → materialize/校验 → 标记 → 发布。

外部 installer 没有可用 SHA-1 时，后端在写入版本目录/共享库之前暂停，并通过
`InstallerApprovalService` 请求前端确认。前端显示带高斯模糊遮罩的“停止安装/继续安装”
卡片；停止会终止操作，不保留版本、staging 或安装器文件。
独立 OptiFine 先安装 base 版本，再由官方 installer 生成独立 Profile；Forge 组合的 base 版本
在 Forge installer 成功之后才安装，因此 Forge 确认阶段停止也不会留下 base 版本。

新实例先写 staging；失败清理 staging；实例扫描忽略 staging 前缀。
安装入口统一使用 `InstallationCoordinator`：实例锁按 ID 排序，随后才允许共享库写锁。
共享库事务在 `begin()` 时不抢写锁，下载和外部 installer 在锁外完成；`materialize()` 才合并
暂存库并获取短时写锁。共享库读取使用 `SharedLibraryReadLease`，多个读取可以并发，写事务等待
读取结束。journal、备份、committed 标记和库文件替换执行 `force`；目录 fsync 为平台相关的
best-effort。
原版、外部 loader 和 Modpack 当前都先提交共享库事务，再提交 `VersionDirectoryStage`；该顺序
避免“版本已发布但共享库未提交”，但不构成跨资源原子事务；OptiFine 在共享库事务提交后不再
响应普通取消，避免共享库已提交而版本目录被取消清理。`VersionDirectoryStage` 创建时写入
`.caml-install` 恢复记录，发布或普通失败后清理。后端启动时只读枚举默认、当前和历史游戏目录并执行
恢复：目标目录已存在则保留，否则删除未发布 staging；两类已知的无主版本/Modpack staging 也会清理。
已提交共享库按 additive 缓存保留，不回滚或删除，后续安装可以复用。版本目录移动仍是尽力原子。
Mod 更新和系统临时目录的强杀/断电清理不属于这套恢复记录，仍待统一。

共享 `mods/` 中的 OptiFine mod 采用独立的所有权约定：目标已存在且字节一致时只复用、不取得
删除权；目标内容不同、同名非普通文件、目录归属不明，或共享 `mods/` 中存在其他版本的
OptiFine 文件时，保留原文件并以 `download.setup.optifineModConflict` 报告冲突。共享 mods
的冲突识别覆盖官方正式版 `OptiFine_<game>_<type>_<patch>.jar`、预览版
`preview_OptiFine_...jar` 和安装器生成的 `OptiFine-<game>_<type>_<patch>.jar`；
`OptiFineHelper.jar` 等相似名称不视为 OptiFine，`.jar.disabled` 禁用文件会被识别但不作为
活动冲突阻止安装。发布和回滚
按规范化共享 `mods/` 目录串行化，锁只覆盖最终发布/回滚的短操作。同一进程内按目标维护活跃
参与者与提交状态，并以独立状态对象区分同一路径上的不同文件生命周期；每个任务只修改自己
加入的状态，旧任务不得影响后续新文件。任一参与者成功复用或提交后，其他参与者失败不得删除
该目标；只有全部参与者均失败、无人提交且文件身份与 SHA-256 仍匹配时，才回滚本次实际创建的
目标。发布前记录临时
文件身份与 SHA-256，发布后重新核对目标身份和摘要；身份无法确认或摘要不一致时保留目标文件
并记录警告，不执行无条件删除。回滚删除前也会再次核对身份与摘要，只有确认是本次创建、无人
提交且仍匹配的普通文件才尝试删除。但普通 Java 路径检查与最终删除之间仍存在无法完全消除的
外部并发替换窗口：检查完成后、删除前若目标被外部程序替换，回滚仍可能删除替换后的文件；该
窗口是已知限制，不能承诺绝对不删除外部替换文件。若需要更强的文件安全保证，后续需单独设计
文件发布与回滚协议。即使回滚删除或目录同步失败，最后一个参与者退出时也会移除对应生命周期
状态，避免后续复用继承旧任务的删除权。共享库提交后
不再响应普通取消，但共享库已提交而版本目录最终未发布时仍只能保留 additive 共享库，这是现有
跨资源提交边界。

Fabric/Quilt 安装的可选 API 文件会在版本目录提交后复制到共享根目录 `mods/`，当前不纳入
`SharedLibraryTransaction` 回滚：即使调用方传入外层事务并最终回滚，共享根目录中已有的同名 API
文件也可能已被覆盖。正常整合包映射当前使用 `Optional.empty()`，不会携带 API 文件；该问题与
R4-4 的外部替换窗口同属文件发布/回滚边界，登记为后续独立文件发布问题统一处理。版本 staging
目录的清理由外层调用方负责，不能仅凭目录仍存在判定分派器失败。

### 5.1 前端受管下载入口与目标快照

- 版本安装入口：`DownloadsView` → `DownloadsViewModel.startVersionInstall`/`startVersionInstallNow` →
  `VersionInstallViewModel` → `DownloadTaskRunner.startManaged` → `DownloadTask.createManaged` →
  `FrontendServices.startManagedDownload`（登记任务列表后调用 `DownloadChannel.submit`，锁内登记唯一活动集合，
  锁外执行唯一 `executor.execute(entry.futureTask())`）→ 单线程 `downloadExecutor` → worker
  `DownloadChannel.tryStart` / `Control.tryStart()` → `CAMLBackend.downloads().installInstance(...)`。
  正式 UI 路径由 `DownloadsView` 在最终确认阶段捕获 `DownloadTaskSnapshot`，通过显式
  `DownloadsViewModel.startVersionInstallNow(request, snapshot, ...)` 传入
  `VersionInstallViewModel.startVersionInstallNow(request, snapshot, ...)`。无显式快照的
  `VersionInstallViewModel.startVersionInstallNow(request, onStarted)` 是兼容入口，在入队前自行捕获快照；
  `startVersionInstall` 在 Java 兼容性检查前捕获来源代次快照仅用于检测选择过期，检查完成后走提交路径。
  两条路径都在入队前确定任务策略快照，不在后台重新读取默认值。
- 内容安装入口：`ModDetailView.startDownload` 在 FX 线程通过 `ContentDetailViewModel.currentInstallTarget`
  捕获 `ContentInstallTarget`，再经 `ContentDetailViewModel.installAtTarget` →
  `DownloadsViewModel.startContentInstallAtTarget` → `ContentDownloadViewModel.startContentInstallAtTarget`
  → `startContentInstallWork` 进入受管任务。目标包含规范化绝对 `gameDirectory`、非空白
  `instanceId` 与 `VersionIsolationMode`（整合包强制 `FULL`，普通内容来自提交时的隔离设置）。
  `ContentInstallTarget` 不持有 `LaunchSettings`、JavaFX Property，也不在 FX 线程做文件系统探测。
- 两类快照职责分离：`DownloadTaskSnapshot` 冻结下载策略（来源、并发、解压限制、`sourceRevision`），
  在任务提交/入队前捕获；`ContentInstallTarget` 冻结安装落点与隔离模式，在页面点击时捕获并贯穿工作体
  和成功回调。二者互不替代；显式目标入口不会把目标降级为实例名字符串，也不会在执行期间重新读取
  `LaunchSettings.gameDirectory()`、`fullVersionIsolation()` 或 `selectedInstanceId()`。
- 排队取消：任务尚在 `QUEUED` 时 `cancel()` 直接转为 `CANCELLED`，`token.cancel()` 阻止工作体进入，
  已受理时取消排队 `FutureTask`，不调用业务成功/失败回调；同一单线程队列的后续任务继续执行。提交前或登记
  监听器内同步取消也走同一路径，只通知一次终态。
- 运行中取消与清理：`RUNNING` 收到取消后进入 `CANCELLING`，`token.cancel()` 与
  `FutureTask.cancel(true)` 只发送一次信号；在 worker 的 finally/清理退出前保持 `CANCELLING`，不派发终态、
  不恢复内容详情按钮、不启动后继任务。worker 退出后按实际结果唯一裁决：取消类异常或中断为
  `CANCELLED`；独立 HTTP/IO/校验/后端错误为 `FAILED` 并保留错误码与失败文案；已正常返回为 `SUCCEEDED`。
- 三种完成语义分离：后端返回/抛出业务结果是业务完成；worker 返回/抛出并完成 finally 清理是物理退出；
  `Platform.runLater` 执行回调才是 FX 交付。受管任务在 `ManagedDownload.finishTerminal` 中先移除活动登记再
  排队 FX 交付；旧 `AsyncTaskHandle` 逻辑完成可在物理退出前发生，但不能跳过 `afterRemoval` 注销依赖阶段，
  且完整关闭后尚未执行的旧 FX 回调由 `whileDownloadChannelOpen` 抑制。不得把逻辑句柄完成、工作体退出和
  FX 回调开始执行合并为同一事件。
- 已提交成功：后端已完成实际写入并正常返回时，即使清理期间收到取消请求也按 `SUCCEEDED` 处理，成功
  回调与实例刷新各一次，不把已落盘结果改报为取消。普通版本/整合包成功后的实例选择仅在当前游戏目录
  规范化后等于提交目录时更新；`onInstanceInstalled` 也只对当前目录触发界面刷新，切到别的目录不会污染
  当前选择，也不会重复通知。
- 审批等待：无哈希 installer 暂停等待 `InstallerApprovalService` 确认时，取消会令工作体退出；后续重新
  安装必须重新请求审批，不能复用已取消/已拒绝的确认。`MainViewModel` 在撤回或关闭时完成待审批 future
  为 `false`，审批发布与清理带同步重入保护。运行取消与等待已置位的中断同时发生时，仍等待工作体退出
  后再终结，不吞掉独立错误。
- 重试与快照：任务内自动重试沿用原 `DownloadTaskSnapshot` 和原 `ContentInstallTarget`，设置变化只影响
  之后提交的新任务；手动重试创建新任务并重新捕获当前策略/目标。`onPlanRetry` 清理当前计划统计但
  不改变累计下载语义。
- Mod 更新正式入口：管理页由 `ManageInstancesView` 生成 `ModUpdateRequest`（冻结的
  `ContentInstallTarget`、当前基础文件名与显式 `ModFile`），经
  `HomeViewModel.startModUpdate` → `DownloadsViewModel.startModUpdate` →
  `ContentDownloadViewModel.startModUpdate` → `DownloadTaskRunner.startManaged` 登记受管任务。
  `ContentDownloadViewModel` 用 `ModUpdateKey(target, currentFileName)` 复用同键非终态任务并防止重复
  提交；执行令牌由 `DownloadTask.createManaged` 产生并由 `ManagedDownload` 交给工作体。该更新使用显式
  `ModFile` 的地址与校验值，不捕获或重读 `DownloadTaskSnapshot`。页面关闭只移除观察关系，不取消真实
  受管更新；页面重建后通过 `activeModUpdate` 恢复观察。成功更新按目标递增
  `modUpdateGeneration`，页面扫描据此重新加载，避免旧扫描覆盖新结果。
- 资源保护分工：前端 `ModUpdateKey` 与单线程 `downloadExecutor` 只承担业务任务去重和排队；
  `settingsExecutor` 独立执行启停，因此同一进程内更新与启停仍可同时到达后端。共享 Mod 目录的最终互斥由
  同 JVM 的 `ModDirectoryLock` 承担，键为规范化绝对实际 `modsDirectory`；它不提供跨进程或完整物理别名
  解析。普通 MOD 下载经 `ModService → ModDownloadTransaction` 使用同一目录锁，OptiFine NONE 共享发布经
  `PendingOptiFineMod.acquirePublicationLock` 使用同一目录锁；下载网络阶段和等待提交阶段不持有目录锁。
- 普通 MOD 下载与更新一样分为预检、网络、提交三段：预检在目录锁下确认目标并准备独立 staging，网络阶段
  仅保留实例锁，下载完成后重新获取目录锁、复核目标身份/冲突并发布。发布失败按所有权清理 staging；
  `ModDownloadTransaction` 的身份凭据（`target-identity`、`target-identity-aux-*`、`download-identity-*`）
  只在归属可确认时清理。更新与普通下载在目标相同或目录相同的情况下由目录锁串行化，过期事务拒绝覆盖新
  目标或新配置。
- OptiFine 共享发布仅在 NONE 隔离且目标位于根 `mods` 时获取目录锁；锁顺序为
  `InstanceInstallLock` → `ModDirectoryLock` → `SharedLibraryTransaction` 写锁 →
  `PendingOptiFineMod` 条纹锁。`afterLibraryCommit` 回调、版本目录提交和失败回滚均在目录锁内完成；
  已持有共享库写锁时快速拒绝反向获取目录锁。FULL、Standalone、Legacy Forge 与 noop 路径不获取根
  `mods` 目录锁。
- 正式管理页 Mod 更新时序：
  1. `ManageInstancesView` 从当前 `InstanceDetails` 与页面目标冻结 `ContentInstallTarget`，并解析待更新的
     当前基础文件名和 `latestFile`。
  2. `buildUpdateRequest` 构造不可变 `ModUpdateRequest`。
  3. `ContentDownloadViewModel.startModUpdate` 检查同 `ModUpdateKey` 的活动任务，复用未终态任务；无活动
     任务时在提交集合保护下创建新任务。
  4. `DownloadTaskRunner.startManaged` 创建受管 `DownloadTask` 与令牌；`FrontendServices.startManagedDownload`
     先登记任务列表，再经 `DownloadChannel.submit` 锁内加入唯一活动集合，锁外提交到单线程 `downloadExecutor`
     的唯一 `FutureTask`。
  5. worker 进入 `ManagedDownload.runWork`，通过 `DownloadChannel.tryStart` / `Control.tryStart()` 从
     `QUEUED` 进入 `RUNNING` 并取得执行令牌。
  6. 工作体调用 `BackendInstances.updateInstanceMod` 显式重载；后端校验文件名与令牌后获取实例锁。
  7. 后端按隔离模式解析实际 `modsDirectory`（NONE/FULL，整合包强制 FULL），进入
     `ModUpdateTransaction.execute`；预检阶段获取实际目录的 `ModDirectoryLock`，完成预检后释放。
  8. 在目录锁下检查源文件唯一性、相关文件名无损往返、目标冲突、目标路径、当前配置状态与取消令牌。
  9. 保持实例锁但不持有目录锁，在 `mods` 下创建 staging，调用 `ModService.downloadTo` 下载并执行下载层
     完整性校验；下载结束后重新获取 `ModDirectoryLock`。
  10. 在目录锁下重读有效禁用状态并比较下载前快照，复核源文件路径、大小、禁用状态、摘要和文件身份，
      备份旧源并验证备份，再复核目标与源；配置变化时拒绝并清理 staging。
  11. 发布目标文件：同路径更新使用 `AtomicFiles.replace` 并确认已发布身份；异名更新严格按
      `AtomicFiles.createOnly` → `targetPublished = true` → `confirmPublishedTarget` →
      `Files.delete(confirmed.path())` → `sourceDeleted = true` → `persist.write` 执行，且
      `persist.write` 进入下一步的目录级状态提交。
  12. 通过 `settingsService.replaceModStateForDirectory` 提交目录级 ENABLED/DISABLED 状态；目标已有显式
      状态冲突时拒绝提交。
  13. 正常返回且工作体退出后，`ManagedDownload.finishTerminal` 先将任务移出 `DownloadChannel` 活动登记，再将
      任务置为 `SUCCEEDED` 并在 FX 线程派发终态监听；活动任务被清理并递增代次，页面重新扫描并刷新。
  14. 发布或配置提交失败时，后端在仍持有目录锁时按所有权检查回滚目标与旧源，不完整回滚保留 staging；
      `ManagedDownload` 将取消类处理标记为 `CANCELLED`，其他独立错误标记为 `FAILED`，页面显示失败并
      刷新可重试状态。
- 取消与终态：`RUNNING` 收到取消请求后进入 `CANCELLING`，只发送一次令牌取消和中断信号；工作体退出前
  不派发终态。`DownloadTask.cancel()` 通过 `Control.cancel()` 领取并执行绑定的取消动作；直接
  `Control.requestCancel()` 只返回 `CancelResult`，由关闭路径等调用方处理。正常返回（包括已经进入提交段后
  完成写入）按 `SUCCEEDED` 处理，不会因迟到取消回滚已提交结果；取消类异常为 `CANCELLED`，独立
  HTTP/IO/校验/后端异常为 `FAILED`。失败后重试会创建新的任务和新的有效令牌，不能复用已取消令牌。
  `FrontendServices` 完整关闭后抑制迟到的 FX 回调；页面 `dispose` 移除观察关系并关闭页面作用域，但不取消
  真实受管更新，关闭后不会收到已失效作用域的更新；正式应用退出通过 `MainViewModel.shutdown` 调用
  `FrontendServices.shutdown`，与页面释放是两套协议。
- 兼容入口：`DownloadsViewModel.downloadMod`、`downloadContent`、`installModpack` 返回
  `AsyncTaskHandle` 的旧入口仍保留，入口处捕获 `DownloadTaskSnapshot` 后经 `LegacyDownloadAdapter` →
  `DownloadChannel` 与受管任务共用单一线程 `downloadExecutor` 和唯一物理提交（不产生受管六态记录）；
  `InstanceContentViewModel.updateInstanceMod` 及 `HomeViewModel.updateInstanceMod` 转发也仍保留，继续走
  `runDownload` 并调用 `BackendInstances.updateInstanceMod` 旧重载（不捕获 `DownloadTaskSnapshot`，由后端在
  锁内创建取消令牌）。正式管理页不调用这些旧入口。`DownloadTaskRunner.start`/`Start`、
  `LegacyDownloadRun`/`attachFuture`/`futureCancelRequested` 已删除；目录扫描使用独立
  `directoryScanExecutor`，不与下载队列共用线程。

## 6. 下载计划

`DownloadPlanner` 计划：

- 客户端 jar；
- libraries（含 natives classifier、旧式无 downloads 库）；
- asset index、log4j 配置；
- 资源对象由 `AssetDownloadPlanner` 计划。

`DownloadItem` 包含 label、候选 URI、目标路径、SHA-1、大小和 headers。
内容下载在 SHA-1 与 MD5 都缺失时拒绝。

## 7. 下载执行

```text
DownloadExecutor
  → FileDownloader（候选源/重试）
  → DownloadAttempt
      ├─ SingleStreamDownload
      └─ SegmentedDownload + SegmentResumeState
```

- 单流：临时 `.part`、校验、移动。
- 分片：Range 探测、If-Range/ETag/Last-Modified、`.part.json` 检查点、固定上限分片。
- 取消：令牌检查；取消/终止性失败清理；可恢复失败保留检查点。
- `ReadTimeoutInputStream` 监控读超时。
- 读超时 watchdog 共用一个线程，底层 `close()` 阻塞会影响其他下载，属于已知风险。

## 8. 资源对象与旧版资源

- `assetIndex.virtual=true`：文件复制到 `assets/virtual/<assetId>`，并把 `assetsDirectory` 指向该目录。
- `map_to_resources=true`：文件复制到游戏根 `resources`；不单独重定向 assets 目录。
- 两者可同时存在，分别处理。
- 资源对象路径按 hash 前两位分桶；写入经过 `SafePaths`。

## 9. 实例命名与隔离

- 实例名由 `InstanceNameRules` 校验；当前允许 staging 前缀和部分尾随空格，属于待修复项。
- 实例路径统一由 `InstanceId`、`InstancePaths` 和 `InstanceLayout` 解析；内容文件禁用状态
  由 `ContentFileResolver` 统一识别，Mod 元数据由 `ModMetadataReader` 统一读取。
- FULL：`--gameDir` 指向 `versions/<id>`。
- NONE：`--gameDir` 指向游戏根目录。
- 整合包实例存在 `.caml-modpack.json` 时，启动和实例内容入口强制 FULL。
- `libraries` 与 `assets` 始终来自游戏根目录。

## 10. Java 选择

`JavaVersionAdvisor` 根据 manifest `javaVersion`、loader、旧版 Linux/LaunchWrapper 给出建议；
`JavaLocator` 扫描 `JAVA_HOME`、PATH、常见目录、`<data>/java` 和手动添加路径；
游戏自动扫描排除启动器 `java.home`，installer 工具选择则通过 `discoverForTools()` 包含它。
`JavaRuntimeSelector` 统一最佳/精确/最接近运行时排序，`PlatformInfo` 统一平台识别。

- 自动选择使用最接近要求的运行时。
- 手动路径可保存/禁用/启用，但目前不会进入自动 `discover()`。
- 版本建议是软建议，前端负责阻塞确认；后端 `allowIncompatibleJava` 参数当前未实际使用。

## 11. 启动前准备

1. 启动会话绑定 `DownloadTaskSnapshot`，Java 预检与警告继续沿用同一快照。
2. `VersionInstaller` 确保实例文件完整。
3. 解析 Java。
4. 解析 FULL/NONE 游戏数据目录；整合包强制 FULL。
5. 自动游戏语言写入 `options.txt`。
6. NeoForge 2.6.2 Vulkan 修复。
7. `VirtualAssetInstaller` 准备旧版虚拟资源。
8. `NativeExtractor` 解压 natives，并在启动前清理陈旧文件。
9. `ClasspathBuilder` 生成 classpath。
10. 参数构建与占位符替换。
11. `ProcessLauncher` 启动进程。

## 12. classpath

- 客户端 jar 优先。
- libraries 按 manifest 顺序；native-only 库跳过。
- BootstrapLauncher 使用 `-jar` 语义；普通版本使用 `-cp`。
- OptiFine patch jar 延后追加；当前只保留最后一个 patch，属于已知风险。
- classpath 为空时不追加 `-cp`（当前实现仍可能生成空选项，测试待补）。

## 13. 启动参数

JVM：

- `-Xmx`/`-Xms`；
- authlib-injector `-javaagent` 与 prefetched；
- manifest `arguments.jvm`；
- Log4j `-Dlog4j.configurationFile`；
- 用户 JVM 参数；
- `-Djava.library.path`；
- `-cp <classpath>`（若尚未存在）。

游戏：

- `arguments.game` 或旧 `minecraftArguments`；
- 用户游戏参数；
- `--fullscreen`。

占位符包括：`auth_player_name`、`version_name`、`game_directory`、`assets_root`、
`assets_index_name`、`auth_uuid`、`auth_access_token`、`auth_session`、`user_type`、
`user_properties`、`version_type`、`natives_directory`、`launcher_name`、`launcher_version`、
`classpath`、`classpath_separator`、`library_directory`、`game_assets`、`resolution_width`、
`resolution_height`、`clientid`、`auth_xuid`。

未知占位符会抛出 `launch.placeholderUnresolved`，不会把 `${...}` 交给游戏。
占位符由 `LaunchPlaceholders` 统一构建和展开；旧 `minecraftArguments` 仍按空白切分。

## 14. 进程

- 命令使用 `List<String>`；工作目录、环境变量、stdout/stderr 明确设置。
- stdout/stderr 在进程层合并为单一输出流；每行流式累计退出分类和崩溃信号，覆盖整段输出，
  不保留全部文本，顺序与进程写入一致。
- 退出后按启动时间读取实际游戏数据目录下的 `logs/latest.log`、`logs/debug.log`、
  `crash-reports/*.txt` 和 `hs_err_pid*.log`，补充崩溃 finding。
- 常见 Windows 原生异常码和 Unix 信号码映射为 `GAME_CRASHED`，并补充
  `crash.rule.nativeCrash`。
- 退出通知携带启动时实际使用的 `gameDataDirectory`；崩溃日志和报告入口不再按当前隔离设置
  重新解析。
- 前端 `MainView` 把未关闭的崩溃卡片纳入视图快照，语言重建后恢复；关闭后不会重复弹出。
- 启动会话由后端 `GameSessionManager` 维护；不同实例可并行，直接 backend API 同样拒绝同实例
  重复启动；`sessionId` 贯穿进程日志、退出和崩溃归属，失败、取消和退出均写入后端终态；
  版本安装完成后的 classpath/natives/进程启动持有共享库读租约。
- `GameLaunchService.stopSession` 统一会话终止：运行中会话停止进程并进入 EXITED，
  STARTING/LAUNCHING 仍走取消；`cancelSession` 委托同一入口。
- `GameExitType`：NORMAL、USER_STOPPED、JVM_START_FAILED、GAME_CRASHED、
  PERMISSION_DENIED、UNKNOWN。
- `CrashAnalyzer` 识别 OOM、Java/JVM、Mod、加载器/Mixin、图形、权限、路径和未知原因。
- `GameProcess.stop()`：终止后代 → destroy → 3 秒等待 → destroyForcibly。
- 前端停止按钮尚未实现。

## 15. Linux xrandr 预检

旧版 LWJGL 2 在缺少 `xrandr` 时启动前提示；提示不阻止启动。
当前预检不完整评估 rules/clientreq，属于已知风险。
预检与进程启动共用 `LaunchEnvironment` 的 PATH 规则，并支持 `LaunchOptions.environmentVariables()`
中的 PATH 覆盖。

## 16. 测试

已覆盖：规则、继承、参数、classpath、SHA-1/MD5、Range/续传、取消、staging、安装锁顺序、
共享库短事务/读租约/恢复、跨资源发布失败与启动恢复、Forge/NeoForge 重试、退出分类、崩溃规则、
假客户端端到端、请求级下载策略快照（来源切换、配置发布、归档/并发冻结、缓存顺序、前端排队与
启动会话绑定）、前端受管下载六态与单一终态、排队取消、运行清理、已提交成功、独立错误保留、
审批等待取消、共享单线程队列与目录扫描隔离、`ContentInstallTarget` 目录/实例/隔离冻结和 R5–R9 回归。
缺口：installer 缺失哈希、symlink、真实断电故障注入、Linux 五加载器之外矩阵、前端停止/回滚。
