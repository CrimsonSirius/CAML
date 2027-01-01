# 变更记录

> 本文件只记录已落地改动。每条固定“日期、基线、改动、验证、当时未实施”。
> 当前能力见 [Implement.md](Implement.md)；未来能力见 [roadmap.md](roadmap.md)。

## 2027-01-01 CAMLdebt A07-R1 修复执行器架构误报、下载旁路漏检及审计错误

基线：`9f3b2318da25511002c3dce062d7d55288492196`（PR #414）。本轮在未提交工作区完成，最终提交 SHA 待审核后生成。

- 生产 `src/main` 零修改。删除 A07 对全前端 `ExecutorService.execute` 的方法名禁令：隔离复现确认其误报合法
  `FrontendServices.checkExecutor.execute`，并漏检 `downloadExecutor.submit`、转换 `Executor`/`ExecutorService`
  别名后提交。改为基于 `JavaFieldAccess` 的精确字段规则：`FrontendServices.downloadExecutor` 仅允许构造器
  `GET/SET` 与 `shutdownDownloadChannel` `GET`；`DownloadChannel.executor` 仅允许构造器 `SET` 与 `submit` `GET`。
- 唯一物理提交断言改为检查 `DownloadChannel.submit` 存在、`DownloadChannel` 内 `ExecutorService/Executor.execute`
  调用来源恰为 `["submit"]`、不存在 `executor.submit` 二次包装且不依赖执行器工厂；`checkExecutor`、
  `metadataExecutor`、`directoryScanExecutor` 等非下载执行器保持合法。
- 新增精确防恢复断言：生产类型不含 `FrontendServices$LegacyDownloadRun`；
  `FrontendServices`/`DownloadChannel`/`LegacyDownloadAdapter` 及其嵌套类型不恢复 `attachFuture` 或
  `futureCancelRequested`；`DownloadTaskRunner.start`/`$Start` 既有规则保留，无关测试夹具同名成员不误报。
- 新增 T01–T20 字段访问夹具：覆盖合法构造器读取/初始化、关闭读取、`submit` 读取、非法 `execute`/`submit`、
  `Executor`/`ExecutorService` 别名、返回/传参/外部类访问、非授权写入、无关类同名字段、合法其他执行器与自定义
  `execute`。隔离生产变异 M01–M17 均编译成功：M02 合法代码不再误报，M03–M06/M08–M09/M11 被捕获，
  M10/M16 合法通过，M13–M15 旧机制恢复被拒绝，M12/M17 恢复后 25/25 通过；正式仓库无变异残留。
- 修正第 18–19 节审计事实：`BackendDownloads.downloadContent` 6/7/8 参数与 8 参显式快照调用；
  `DownloadsViewModel.startContentInstall` 的 0 正式页面直接/1 兼容转发；`Work<T>` 4 个 lambda 分布在 2 类、
  `startManaged` 3 调用点；防恢复范围与 T20 分类；T37 改映射到 `t09`/`assertLegacyRunningCancellation`；
  同步复核其他重载、`submit` 目标链与调用计数，并追加第 21 节。
- 验证：`ArchitectureBoundaryTest` 25/25；前端关联 11 类 196/196；额外三轮架构测试均 25/25；最终全量
  `./gradlew test --continue --rerun-tasks`：CAMLBackend 2596（2529 passed、67 skipped）、CAMLFront 663、
  CAMLLanguage 4、CAMLUI 1，合计 3264 tests / 3197 passed / 67 skipped / 0 failures / 0 errors。67 项均为既有
  平台条件跳过（`ModDownloadTransactionTest` 49、`ModToggleTransactionTest` 16、
  `ModStateMigrationCollectorTest` 2）。

当时未实施：B01、B02、B03、B04、P0-4.3；未开始后续下载调度重构，生产代码零修改。

## 2027-01-01 CAMLdebt A07 下载兼容期最终审计与架构防回退

基线：`9c35e1c76a899df8ba00458431d3864b09a9f85d`（PR #413）。本轮在未提交工作区完成，最终提交 SHA 待审核后生成。

- 生产 `src/main` 零修改。补强 `ArchitectureBoundaryTest`：View 访问规则使用精确 owner
  `org.chs.camlauncher.backend.download.DownloadListener` 的 8 个目标签名；禁止 View 构造 `DownloadTask` 或调用
  `createManaged`；约束 `DownloadTaskRunner` 保持 package-private final 且无 `start`/`Start`；约束
  `DownloadChannel`/`LegacyDownloadAdapter` 不依赖 JavaFX Scene/View，受管/旧实现不创建执行器，旧适配器不创建
  `DownloadTask`，`DownloadChannel` 是前端唯一 `ExecutorService.execute` 下载物理提交源且计数为 1。
- 新增 T01–T32 隔离夹具：旧规则下 14 个新增违规夹具（8 个接口写入、2 个接口方法引用、2 个任务构造/工厂调用、
  2 个任务方法引用）全部漏检；扩展后精确捕获目标类型/方法，合法 `DownloadListener.NONE`、Lambda、接口实现、
  快照读取、`DownloadTask.cancel()`、监听器注册与无关同名方法均零误报。生产导入断言覆盖五个实际 View 以及
  `DownloadTask`、`Control`、`DownloadTelemetry`、`DownloadListener`、`DownloadChannel`、`ManagedDownload`、
  `LegacyDownloadAdapter`、`DownloadTaskRunner`。
- 仓库外隔离生产变异 M1–M8：接口写入、实例/静态方法引用、直接构造、`createManaged`、状态类依赖
  `DownloadPolicyStore` 均被精确捕获；合法操作零误报；恢复后 `ArchitectureBoundaryTest` 21/21 通过。正式仓库
  无生产故障注入。
- 复核 T33–T50 采用既有下载通道、受管/旧生命周期、真实本地 HTTP 与页面/关闭测试；重发布第 15–20 节审计文档、
  四条证据链和 A01 原清单最终去向；同步 `architecture.md`、`roadmap.md`、`version-download-and-launch.md`、
  `ui.md`。

验证：`ArchitectureBoundaryTest` 21 tests / 0 failures / 0 errors / 0 skipped；后端关联
`InstanceModUpdateTest`/`BackendDownloadPolicyTest`/`GameDirectoryInspectionTest` 共 74/74 通过；前端关联 14 类
241/241 通过；核心七类连续三轮每轮 133/133 通过；最终全量 `./gradlew test --continue --rerun-tasks`：
CAMLBackend 2596（2529 passed、67 skipped）、CAMLFront 659、CAMLLanguage 4、CAMLUI 1，合计 3260 tests /
3193 passed / 67 skipped / 0 failures / 0 errors。67 项跳过为既有平台假设：`ModDownloadTransactionTest` 49、
`ModToggleTransactionTest` 16、`ModStateMigrationCollectorTest` 2。

当时未实施：B01、B02、B03、B04、P0-4.3；通用下载调度、并行下载、持久任务恢复、跨进程文件互斥、Windows/macOS
原生文件验证均未开始；生产代码零修改。

## 2027-01-01 CAMLdebt A06c-R1 修复旧任务注销顺序与关闭快照迟到中断

基线：`d15698d657c99f7c1f68d44297acf70507bba5a9`（PR #412）；实现提交：
`422fcacfedc2f64f3517c82c272af3d20f94b653`；合并：`9c35e1c76a899df8ba00458431d3864b09a9f85d`（PR #413）。

- R1：为 `LegacyDownloadAdapter` 建立 `afterRemoval` 依赖阶段，`FrontendServices.newTask` 分离原始逻辑
  `CompletableFuture` 与业务通知 `CompletionStage`，固定“原 completion 完成 → `DownloadChannel.remove` →
  错误翻译/日志 → FX 投递”顺序；`AsyncTaskHandle` 继续持有原始 completion。
- R2：`cancelForShutdown()` 在锁外根据 `completion.cancel(false)` 的实际返回结果决定是否物理调用
  `futureTask.cancel(true)`，已完成正常/异常任务的关闭快照不再中断其错误翻译。
- 验证：新增双入口回归覆盖完成窗口与关闭快照窗口；`LegacyDownloadChannelTest` 15 项通过，核心四类每轮 103 项
  连续三轮通过，13 类关联回归 196 项通过，全量 3252 tests / 3185 passed / 67 skipped / 0 failures / 0 errors。
  隔离变异 M1–M6 验证了旧实现、单边修复、同时修复、禁用物理取消与恢复结果，正式仓库无变异残留。

当时未实施：A07 架构规则与长期审计更新；未开始 B01、P0-4.3。

## 2027-01-01 CAMLdebt A06c 统一物理下载提交并移除 LegacyDownloadRun

基线：`d33c4903a4f5cbc4744617396bf30855d2b57306`（PR #411）；实现提交：
`1adf0a3166d37fb3af856e6d422c84bb1bf439c4`；合并：`d15698d657c99f7c1f68d44297acf70507bba5a9`（PR #412）。

- `DownloadChannel` 收敛为单一下载登记锁、单一 `LinkedHashSet<Entry>` 活动集合、两个独立 volatile 关闭标志和
  唯一物理提交 `executor.execute(entry.futureTask())`；新增 `LegacyDownloadAdapter` 保留旧入口的
  `CompletableFuture`/`FutureTask`/`AsyncTaskHandle` 语义，删除 `LegacyDownloadRun`、`attachFuture`、
  `futureCancelRequested` 及旧 `downloadExecutor.submit(run)`。原始单线程 `caml-download-worker` 保持不变。
- 迁移 `PausingCancelExecutor` 为包内 `FutureTaskFactory` 注入，`newTaskFor` 改为拒绝 `executor.submit` 隐式
  包装；补充 C01/C03/C14 测试和单一 FutureTask 身份断言。
- 验证：`DownloadChannelContractTest` 42、`LegacyDownloadChannelTest` 13、`ManagedDownloadExecutionTest` 44、
  `DownloadLifecycleAcceptanceTest` 2，共 101 项核心通过；13 类关联回归 194 项通过；全量 3250 tests /
  3183 passed / 67 skipped / 0 failures / 0 errors；隔离变异 M1–M8 完成并恢复。

当时未实施：R1/R2 竞态修复留待审核反馈后的 A06c-R1；A07 与 B01/P0-4.3 未开始。

## 2026-12-31 CAMLdebt A06b 提取统一下载登记与关闭裁决

基线：`5d98aae5fe0338497588ce5d749354d1e546b0f3`（PR #410）；实现提交：
`9f1693e96c2a7b872053cb160ec017b55d03404c`；合并：`d33c4903a4f5cbc4744617396bf30855d2b57306`（PR #411）。

- 新增包内 `DownloadChannel`，集中受管/旧任务登记与移除、开始裁决、两个独立关闭标志及关闭快照；本阶段保留
  两个活动集合和两种物理提交（受管 `execute`、旧 `submit`），不提前实现 A06c 的物理通道统一。
- 部分关闭只处理受管快照，完整关闭一次锁内取得两类快照并在锁外取消，finally 关闭原下载执行器；保持
  `DownloadTaskRunner.startManaged` 和旧 `LegacyDownloadRun` 的历史阶段边界。
- 验证：核心四类 98 项通过（39+13+44+2）；B01–B16 与隔离变异 M1–M7 按 A06b 审核记录完成，正式仓库生产代码
  保持等价重构语义。

当时未实施：A06c 统一下载物理提交与 `LegacyDownloadRun` 删除；A07、B01、P0-4.3 未开始。

## 2026-12-31 R7-C 共享 Mod 目录互斥最终验收

基线：`e4b8b5bb89ea41b9c64a2083db52082b484a9066`（PR #403）。

- 本阶段不修改生产 `src/main`；R7-B1 的 `ModDirectoryLock`、R7-B2 的
  `ModDownloadTransaction` 身份凭据与提交复核、R7-B3 的 OptiFine NONE 共享发布目录锁均已在前置阶段
  落地。本轮完成 R7-C 验收，确认启停、Mod 更新、普通 MOD 下载、OptiFine NONE 共享发布四条正式写入
  链路遵守同一同 JVM 规范化实际目录锁协议。
- 新增/补强测试：`ModResourceLockIntegrationTest#c36...`（独立 `SettingsService`/`SettingsStore`
  `writeLock` 边界）、`#c41Token...` 与 `#c41PhysicalInterrupt...`（实例锁等待语义）；
  `SharedModDirectoryConcurrencyTest#s36...`（更新 HTTP 期间扫描只看到旧 Mod、不暴露 staging）；
  `OptiFineSharedModConcurrencyTest#c17`–`#c24`（OptiFine 与真实 Mod 更新/普通下载的直接竞争、回滚、
  网络并行与同名目标冲突）；`ManageInstancesModUpdateTest#c27`–`#c33`（真实 JavaFX 双实例页面竞争、
  页面关闭、排队取消、冲突后重试、FULL 隔离和迟到完成）；同时补强 C01 锁归零与 C04/C05 返回结果身份
  断言。
- R7-A 历史 T15–T30 的当前保护、测试证据与关闭状态已追加至
  `design/mod-resource-lock-audit.md` 的“R7-C 最终验收与问题闭环”；同步修正
  `architecture.md` 的资源身份分层与并发边界、`version-download-and-launch.md` 的更新/下载/OptiFine
  资源保护、`roadmap.md` 的 R7 完成状态、`download-compatibility-audit.md` 的当前兼容入口调用统计、
  `mod-disabled-state-audit.md` 的共享目录状态边界。
- R7-C 隔离实验（仓库外副本，正式仓库无生产钩子）：C25 在获取目录锁后、立即取消检查前暂停，token
  取消后不进入 `materialize`（独立计数器保持 0），目标/版本/回调未执行、临时文件清理、锁归零；C26/M5
  删除该检查后计数器变为 1，测试识别回归。C35 在异名更新 `createOnly` 后/删旧源前与删旧源后/配置提交前
  执行真实扫描，分别观察 `[old.jar, new.jar.disabled]` 与 `[new.jar.disabled]`，扫描不修改文件或配置，
  最终 `new.jar.disabled` 与快照 `DISABLED` 一致。
- 反向变异（仓库外隔离副本，均已恢复）：M1 删除更新提交前配置重读 → `s03` 失败；M2 启停绕过目录锁 →
  `s16` 失败；M3 普通下载绕过目录锁 → `c19` 失败；M4 OptiFine 仅在发布内短暂持锁 → `c17` 失败；
  M5 删除获取目录锁后的立即取消检查 → C25 隔离测试失败；M6 移除普通下载目标复核并改为无条件 replace →
  `c23` 失败。

验证：实际执行 Linux JDK 25 / JavaFX 25 定向与全量测试。定向组：后端核心 11 类（含
`ModResourceLockIntegrationTest`）464 tests / 0 failures / 0 errors / 65 skipped；OptiFine 8 类 82 tests /
0 / 0 / 0；状态与持久化 7 类 532 tests / 0 / 0 / 0；前端 8 类 148 tests / 0 / 0 / 0。重复执行：
`OptiFineSharedModConcurrencyTest` 5 轮均 30 / 0 / 0 / 0，`ManageInstancesModUpdateTest` 5 轮均
28 / 0 / 0 / 0，`SharedModDirectoryConcurrencyTest` 3 轮均 36 / 0 / 0 / 0、
`SharedModDownloadConcurrencyTest` 3 轮均 22 / 0 / 0 / 0。全量 `./gradlew test --continue --rerun-tasks`：
CAMLBackend 2596 / 0 / 0 / 67（195 套件）、CAMLFront 590 / 0 / 0 / 0（74 套件）、CAMLLanguage 4 / 0 / 0 / 0、
CAMLUI 1 / 0 / 0 / 0；合计 3191 tests / 0 failures / 0 errors / 67 skipped / 3124 passed（272 套件）。
67 项跳过均为既有平台能力假设：`ModDownloadTransactionTest` 49 项（fileKey 环境 B–E）、
`ModToggleTransactionTest` 16 项（fileKey 不可用）、`ModStateMigrationCollectorTest` 2 项（大小写不敏感 Path）。
未运行 Windows 实机或真实客户端 Smoke。

当时未实施：跨进程共享 Mod 文件锁、完整文件系统别名解析、强一致读取快照、实例锁 token 感知等待、
独立 `SettingsService` 写锁共享、通用下载调度与并行下载、自动历史迁移；CAMLdebt A04 公开兼容下载入口
收拢与 A05 旧 Runner 清理仍待后续任务，不在本轮开始。

## 2026-12-29 R6b 目录级 Mod 状态与受管更新收尾

基线：`7a2db310cae424cbe2b6ad467e9921f856c7e02b`（PR #391）。

- 早期基础：PR #377（`6ea6cd0`）按实际 `modsDirectory` 持久化单个 Mod 显式状态，PR #378（`77d1e11`）
  引入启停文件事务；PR #380（`4a795dc`）修正启停事务跨平台测试契约，PR #381–#383（`a5de4e1`、
  `36131de`、`c60b1a2`）加固文件标识、硬链接身份凭据、部分初始化清理与回滚所有权复核；PR #385
  （`27d4f15`）提供 `replaceModStateForDirectory` 的目录级替换与冲突保护，PR #386（`4366c85`）补强
  替换历史回退与并发结果归属测试。
- PR #387（`115f592`）将目录级状态接入 `BackendInstances` 的正式扫描、启停和更新事务；PR #388
  （`bf64b1e`）严格校验 Mod 文件名并在回滚前关闭正常 staging 清理以保留恢复资料；PR #389
  （`90623a1`）拒绝无法无损往返的匹配候选文件名，避免同显示名误删。
- PR #390（`d0119db`）新增 `ModStateLifecycleIntegrationTest` T01–T36 生命周期测试；PR #391（`ac01bcd`）
  补充 T23 HTTP Handler 完成屏障、T07/T16/T17 文件字节断言和 T37–T40 快照规范目录用例，最终为
  41 个测试方法。正式管理页单个 Mod 更新已进入受管六态任务，安装目标由 `ContentInstallTarget` 冻结，
  活动更新由 `ModUpdateKey` 去重，页面重建后可恢复观察；旧 `AsyncTaskHandle` 兼容入口仍保留。
- 文档收尾同步 `architecture.md` 的正式链路、目录级身份、读取优先级、事务与 R7 并发边界；
  `version-download-and-launch.md` 的 Mod 更新时序与取消语义；`Implement.md`、`roadmap.md` 的能力边界；
  `download-compatibility-audit.md` 的 A03/R6b 兼容入口复核；`mod-disabled-state-audit.md` 的
  T1–T12 当前状态与配置结构。文档收尾未修改生产代码、测试代码、配置格式、Gradle 或语言资源。

验证：本轮实际执行
`./gradlew --configure-on-demand :CAMLBackend:test --rerun --tests '*ModStateLifecycleIntegrationTest' --tests '*InstanceModStateIntegrationTest' --tests '*ModUpdateTransactionTest' --tests '*ModToggleTransactionTest'`
与前端关联回归；后端 XML 合计 278 tests / 0 failures / 0 errors / 16 skipped（16 项为既有
`fileKey` 不可用假设跳过；当前 Linux 文件系统提供 `fileKey`，该路径由仓库外故障注入验证），前端 XML
合计 46 tests / 0 failures / 0 errors / 0 skipped。
具体为 `ModStateLifecycleIntegrationTest` 41、`InstanceModStateIntegrationTest` 97、
`ModUpdateTransactionTest` 33、`ModToggleTransactionTest` 107（16 skipped）；前端
`ArchitectureBoundaryTest` 13、`ManageInstancesModUpdateTest` 21、`ManagedModUpdateTest` 12。

当时未实施：R7 实际物理资源身份与共享 NONE 目录互斥；CAMLdebt A04 公开兼容下载入口收拢；
CAMLdebt A05 删除确认无生产调用的旧 Runner；通用下载调度与并行下载；批量 Mod 更新/删除；自动历史
迁移的产品决策与生产触发链路；跨进程和断电恢复专项。

## 2026-12-21 P0-4.2 最终审核修复 R10–R13

基线：`2528ed7`。

- R10：`ContentDownloadViewModel.startContentInstall` 旧 String 入口改用 `trim().isBlank()`，并将非 null
  纯空白实例名规范为空字符串交给原后台校验路径；ASCII 空格、制表符、U+3000、U+2003 均异步失败、不写
  目标文件，旧入口的 null 与无游戏目录行为保留；扩展 `legacyStringInstallEntryKeepsNoDirectoryErrorAndAsyncInstanceValidation`。
- R11：`ArchitectureBoundaryTest` 将 `DownloadPolicyStore` 从 `resideInAnyPackage` 中移出，增加
  `haveFullyQualifiedName` 独立规则；在隔离临时副本中为 `DownloadTaskLifecycle` 注入 Store 字段验证旧规则
  放行、新规则报告 Architecture Violation、恢复干净生产代码后通过。
- R12：View 访问规则改用 `JavaAccess<?>` + `accessTargetWhere`，补充 `DownloadTelemetry` 的
  `onProgress`/`onSummary`/`onPlanRetry`/`onStage`；通过隔离夹具验证普通调用、方法引用、Control 访问和
  遥测写入均被拦截，合法快照/取消/监听器操作及无关同名方法不被误拦截。
- R13：修正版本安装快照捕获点文档（正式路径由 `DownloadsView` 最终确认阶段捕获并传入显式重载；
  `VersionInstallViewModel` 内捕获为兼容路径）；缩小架构测试保障范围表述；路线图明确受管安装覆盖范围与
  旧 `runDownload`/`AsyncTaskHandle` 兼容入口仍共用单线程下载执行器。

验证：定向测试通过（CAMLFront 150，0 failure / 0 error / 0 skipped）；`./gradlew test --continue`
及强制重跑通过（CAMLBackend 825、CAMLFront 545、CAMLLanguage 4、CAMLUI 1，合计 1375，
0 failure / 0 error / 0 skipped）；`git diff --check` 通过。

当时未实施：未改变下载线程池/调度策略，未进入 P0-4.3；真实游戏客户端、Windows 矩阵与真实安装器未验证。

## 2026-12-21 P0-4.2 最终验收与 06 收尾修复

基线：`6545be8`。

- R8：`DownloadTaskIntegrationTest#modpackInstallKeepsCapturedDirectoryAndInstanceWhenSettingChangesDuringButtonDisable`
  为 `/pack.zip` 增加请求开始/释放两个 `CountDownLatch` 屏障，读取活动目标前保持 HTTP 未返回，读取后
  才释放，并在 `finally` 中保证释放；保留原有文件落点、成功通知、实例选择和目录断言，消除测试时序竞争。
- R9：`ContentInstallTarget` 将实例名校验由 `trim()` 后 `isEmpty()` 改为 `isBlank()`，拒绝 ASCII 空格、
  制表符、U+3000 和 U+2003；旧 String 兼容入口继续保留原有异步错误处理契约，未改变后端实例名规则。
- 架构验收：`ArchitectureBoundaryTest` 增加下载纯状态类隔离、View 只读任务状态/只发取消请求、ViewModel
  不读取后端 `DownloadPolicyStore`/`SettingsService`、任务与下载 ViewModel 不创建执行池等规则，并显式
  断言选择器命中现有类型，避免空集合假通过。
- 验收测试：新增 `DownloadLifecycleAcceptanceTest`，覆盖受管任务与旧 `runDownload` 共用单队列、工作体
  并发不超过 1 的提交顺序，以及取消后独立 `BackendException` 保留原错误码与失败文案；A01–A16 矩阵由
  既有定向测试与新增测试共同提供证据。
- 文档同步：`architecture.md`、`version-download-and-launch.md`、`ui.md`、`roadmap.md` 记录六态状态
  唯一来源、共享进度投影、`DownloadTaskSnapshot` 与 `ContentInstallTarget` 职责分离、真实入口、取消
  决策、FX 交付、页面释放和整体调度仍为部分完成的限制。

验证：前后端及语言定向测试通过（CAMLFront 359、CAMLBackend 14、CAMLLanguage 4，均 0 failure / 0 error /
0 skipped）；竞争测试三轮每轮 75 项通过，XML 报告保存于 `CAMLFront/build/p042-evidence/round-1..3`；
`./gradlew test --continue` 通过（CAMLBackend 825、CAMLFront 543、CAMLLanguage 4、CAMLUI 1，合计 1373，
0 failure / 0 error / 0 skipped）；`git diff --check` 通过。

当时未实施：下载/安装/内容更新仍共享单线程 `downloadExecutor`，未实现跨任务并行、持久队列或跨进程恢复；
内容下载创建任务后仍不自动进入进度详情页；未进行真实安装器/真实游戏客户端与 Windows 矩阵复测。

## 2026-12-20 P0-3.8 审核补强：整合包选择与旧入口来源冻结

基线：`d0d483f`。

- 修复整合包安装成功回调在游戏目录已切换时覆盖当前目录实例选择：仅当前游戏目录规范化后仍等于
  提交目录时才自动选择新实例；当前目录为空、切换目录、失败或取消均不修改选择。
- 旧 `VersionInstaller` 直接入口在入口处冻结清单、下载计划与资源计划各自的注入来源快照；相同
  Provider 复用同一次捕获，保留独立注入能力；旧清单查询沿用调用方指定的精确缓存路径，显式路径
  不重读 Provider。
- `ArchitectureBoundaryTest` 增加 `backend.io..` 解压组件覆盖，并共享执行组件包选择列表。
- 文档修正兼容入口冻结保证与磁盘缓存隔离机制的准确描述。

验证：`./gradlew --configure-on-demand :CAMLBackend:test --tests '*VersionInstallSnapshotTest'
--tests '*VersionManifestServiceTest' --tests '*VersionManifestCacheTest' --tests '*LoaderSnapshotTest'`
通过；`./gradlew --configure-on-demand :CAMLFront:test --tests '*QueuedDownloadSnapshotTest'
--tests '*ArchitectureBoundaryTest'` 通过；`./gradlew test --continue` 通过（CAMLBackend 823、
CAMLFront 278、CAMLLanguage 4、CAMLUI 1，合计 1106，0 failure / 0 error / 0 skipped）；
`git diff --check` 通过。

当时未实施：真实游戏客户端与 Windows 平台矩阵复测；旧组件的任务级冻结仅覆盖到入口捕获的
兼容来源、并发与解压默认值，不改变旧缓存路径。

## 2026-12-19 P0-3.8 请求级下载策略快照验收

基线：`26be48d`。

- 收尾旧配置下发：`applyPolicy` 与 `BackendDownloads` 旧策略/来源字段保持删除；
  `VersionInstaller` 与 `ExternalLoaderInstaller` 的旧并发默认值收敛为不可变 `LegacyDefaults`，
  只允许旧入口在入口读取一次，显式快照路径不再访问兼容默认值或 `SettingsService`。
- 旧 Maven 查询入口在入口处分别冻结 API 与 `MavenMetadataClient` 的来源快照，保留独立注入
  客户端的兼容语义；API 为空或失败回退 Maven 时不再中途重读 provider。
- `ArchitectureBoundaryTest` 新增执行组件隔离规则：下载、安装、启动、Loader、元数据、内容与
  整合包组件不得依赖 `DownloadPolicyStore` 或 `SettingsService`。
- 补充确定性回归：`ForgeAndNeoForgeServiceTest#legacyFetchVersionsKeepsEntrySourceSnapshotAcrossMavenFallback`
  与 `BackendDownloadPolicyTest#concurrentBackendsKeepPolicyIsolationWhenOnePersistenceFails`。
- 文档同步请求级快照的捕获时机、来源代次、缓存与重试语义、启动会话绑定、兼容入口和不适用的
  路径；`roadmap.md` 将“请求级下载配置快照”标为完成。

验证：`./gradlew :CAMLBackend:compileJava :CAMLFront:compileJava :CAMLBackend:testClasses
:CAMLFront:testClasses` 通过；任务书列出的前后端定向测试及 `DownloadPolicyIsolationTest` /
`BackendDownloadPolicyTest` 三轮 `--rerun-tasks` 重复通过；`./gradlew test --continue` 通过
（CAMLBackend 822、CAMLFront 272、CAMLLanguage 4、CAMLUI 1，合计 1099，0 failure / 0 error /
0 skipped）；`git diff --check` 通过。

当时未实施：真实游戏客户端与 Windows 平台矩阵复测、跨进程并发与断电故障注入；前端
`runDownload` 仍以单线程 lane 串行调度，但每个任务使用各自捕获的快照。

## 2026-12-11 文档补记：发布降级、版本语义、能力清单与更新盲区

仅文档改动，无代码变更。

- `package.md` §7.3：说明 `--latest=false` 后置设置失败时的降级行为。GitHub 按 `created_at`（发布所用提交的日期）取最新，因此从最新提交发版不受影响；从旧提交补发/重发时新发布不会成为 latest，`UpdateService` 查到的仍是更高版本。补救方式为 `force_release=true` 重跑。
- `version.md` §2：补记 `Version` 的显示语义——`equals`/`compareTo` 认为 `1.02` 等于 `1.2`，但 `toString()` 保留原始写法，关于页与底栏显示注入时的文本。该行为已由 `VersionTest#keepsOriginalTextForDisplay` 固化，属于刻意设计。
- `README.md`「已实现能力」：补版本号与更新检查条目（此前该能力只出现在模块表与打包说明里）。条目内明确标注遮罩内“更新”按钮尚未绑定动作。
- `roadmap.md` §5：补「最低支持版本/强制更新」。`releases/latest` 只能表达“有更高版本”，无法表达“旧版已不可用”；需要独立版本清单（`latest` + `minimumSupported`）。属 L1 的架构性盲区，不是实现缺口。

验证：每份文档 1 至 3 行新增，`git diff --numstat` 无删除行以外的改动，无末尾换行符变动。

当时未实施：`--latest` 后置步骤本身未改动；`Version.toString()` 未改为规范化输出；更新检查未引入最低支持版本清单。

## 2026-12-11 文档基线机制简化

仅文档改动，无代码变更。

- 11 份当前事实文档（`design/` 下 10 份 + 根 `README.md`）头部删除 `基线：<提交>`，只保留「最后核对：YYYY-MM-DD」。
- 全局基线只在 `README.md` 维护一处；`design/README.md` 的导航说明同步。
- `CONTRIBUTING.md` 文档规则：由「每份文档写核对时间与基线提交」改为「写核对日期；全局基线只在 README 维护」，并说明理由是逐文档标注必然被遗漏。
- 日期按本轮实际复核范围：完整读过的 8 份（`README.md`、`design/README.md`、`architecture.md`、`Implement.md`、`roadmap.md`、`version.md`、`package.md`、`runtime.md`）记为 2026-12-11；未复核的 `auth.md`（2026-12-09）、`version-download-and-launch.md`（2026-12-10）、`ui.md`（2026-12-11）保留原日期。

验证：`git diff --numstat` 每份文档 1 增 1 删，`CONTRIBUTING.md` 2 增 1 删；无末尾换行符改动。`design/change-log.md` 自身的逐轮次基线不受影响。

当时未实施：未加入自动校验任务。基线漂移的根因是内容与代码是否一致，而机器只能比对日期，加校验会制造虚假安全感。

## 2026-12-11 CI artifact 覆盖与 release 段统一

基线：`ca0ff70`。

- `build.yml` 的测试报告与覆盖率 artifact 从手写模块清单改为 `*/build/...` 通配：清单此前漏掉
  `CAMLVersion`（3 个测试类），新增模块也不必再改 workflow；两个 upload 步骤都设
  `if-no-files-found: error`。
- `package-windows.yml` 的分支 push 路径改为与 `package-linux.yml` 一致：先从提交信息解析 PR 号
  （`Merge pull request #N` 与 `(#N)` 两种写法），解析不到才回退 `GITHUB_RUN_NUMBER`。同一提交
  在两个平台产出相同的 `-PcamlRelease` 段，不再出现 Linux 用 PR 号、Windows 用 run number。
- 文档同步：`roadmap.md` 移除「CAMLVersion 测试/覆盖率 artifact」条目；`version.md` 从测试缺口
  移除「非 tag Linux/Windows release 段统一」，并在发布侧补记 release 段的取值规则；
  `package.md` 更新 CI artifact 说明。

验证：两个 workflow 结构核验（无 tab、缩进一致、schema 未变、两处 `sed` 表达式与 Linux 逐字相同）。
YAML 改动未在本地执行，实际打包需由下次 push 触发的 CI 实证。

当时未实施：release 段仍不参与任何校验——文件名校验只看 `-<version>-`，`SHA256SUMS` 也不含它。

## 2026-12-11 收敛下载配置与启动参数所有权

基线：`bf83ff6`。

- 下载配置由不可变 `DownloadPolicy` 统一持有；持久化成功后在同一临界区原子替换并应用，
  不再由 `BackendDownloads` 维护六个可分别变化的配置字段。
- `LaunchSettings` 成为启动参数唯一内存所有者；`SettingsViewModel` 绑定该实例，设置命令负责
  更新内存、持久化并在失败时按代次条件回滚。设置 View 不再直接双写 `LaunchSettings` 和设置服务。
- 游戏目录和实例选择分别由 `MainViewModel` 监听并持久化；`HomeViewModel`、`InstancesViewModel`
  和 `MainView` 中重复的保存路径已删除。
- 补充下载策略不可变性、配置发布不丢兄弟字段，以及现有设置/壳层回归测试。
- 文档：`roadmap.md` 移除「主题首次复制 TOCTOU」条目。该项已由 `75df1a8` 修复
  （`ThemeService.copyAtomically` 只创建、不覆盖，不再先 `Files.exists`），清单此前仍按
  修复前的状态保留，属于假待办。现状位于 [Implement.md](Implement.md)。

验证：`./gradlew cleanTest test` 通过（158 类 / 729 方法，0 failure/error/skipped）。

当时未实施：安装器执行适配器仍持有从策略下发的运行时配置字段；跨整个下载过程的请求级快照和
下载配置并发切换压力测试仍需继续完善。

## 2026-12-11 前端 MVVM 架构重构

基线：`90b2948`。

- 删除 `MainController` 和页面级 Controller 层，新增应用级 `MainViewModel` 及 Home/Downloads/
  Settings/Account/Instances/Content/Tasks ViewModel；`FrontendServices` 承接后端 facade、线程池和错误转换。
- View 改用 ViewModel 属性/命令；当前页面、设置栏目、下载分类、任务选择、崩溃卡片和 installer
  确认请求跨语言重建保留，删除 `MainView.State` 手工快照。
- 主页启动校验与编排、下载安装编排、内容分页、设置校验、账号登录状态和实例二级路由迁入 ViewModel；
  修复旧安装回调捕获旧 `LaunchSettings`、设置页旧回调写 UI 和内存监视器误停问题。
- 新增 `ViewSubscriptions` 并释放主页/实例页对持久 ViewModel 的监听器；ArchUnit 固化 View 不依赖
  旧 Controller/Model 服务、ViewModel 不依赖 View 或 Scene/Stage。
- 补充 Home/Instances/Downloads/Settings/Account/Tasks ViewModel 测试，以及壳层状态与 installer
  确认跨 View 重建测试。

验证：合并 `main` 的崩溃兜底窗口后，`./gradlew test` 通过（156 类 / 727 方法，
0 failure/error/skipped）。

当时未实施：`AsyncTaskHandle` 统一页面作用域、搜索表单/分组展开等纯展示状态恢复、状态与遥测文案
改为可重新本地化的 key + 参数；语言重建仍会取消进行中的账号登录。

## 2026-12-10 前端崩溃兜底窗口

基线：`bf2d5b6`。

- 新增 `FrontendCrash`：安装为 JVM 默认未捕获异常处理器，按“异常类 + 消息”去重、每次会话
  最多弹 3 个窗口、忽略 `CancellationException`/`InterruptedException`，并写一条 `[FATAL]`
  日志让 `LatestLogService` 归档本次日志。呈现失败只退回 stderr，绝不递归。
- 新增 `CrashWindow`：独立 `Stage`，只用内联样式和原生 JavaFX 控件，不依赖主题、`app.css`、
  `CAMLUI` 或 `MainView`，因此能覆盖 `init()` 阶段——那时还没有任何主舞台可替换。
- 新增 `CrashText`：优先读后端语言表，`UiText` 未初始化或语言服务半初始化时退回内置中英文；
  渲染器原样返回键名也算缺失。`UiText.isInitialized()` 用于无副作用探测。
- `CAMLApplication`：`init()` 与 `start()` 分别拆出 `initializeBackendAndState()` 和
  `startInterface()`，启动期失败显式捕获后呈现窗口——这两处抛出的异常不经过默认未捕获异常
  处理器，`LauncherImpl` 会直接 `tkExit`，打包成 GUI 应用时就是“闪一下就没”。`init()` 阶段
  关闭隐式退出并阻塞等窗口关闭（300 秒上限兜底），`start()` 阶段失败后窗口成为唯一出口。
- `stop()` 拆成五段各自兜底，任何一段抛异常都不会跳过 `backend.close()`，避免“关了窗口但
  进程还在 / 下次启动提示 CAML 已在运行”。
- 新增 7 个 `crash.window.*` 文案键及各语言生成器条目，重新生成 11 份 JSON；简体/繁体
  补齐正式译文，其余语言沿用英文默认值。同时修复两处历史上被写坏的汉字段
  （`ZHCNGenerator` 的 `auth.microsoft.loginExpired`、`ZHTWGenerator` 的
  `languageFallback.description`）。

验证：`./gradlew test` 通过（150 类 / 700 方法，0 failure/error/skipped）。
JaCoCo 行覆盖：Backend 74.9%、Front 34.9%、Language 99.4%、CAMLVersion 82.2%。
新增 `FrontendCrashTest`（10 个用例）、`CrashWindowTest`（8 个用例）、`CrashTextTest`
（5 个用例）。

当时未实施：崩溃窗口内的“重启启动器/打开日志目录”入口、崩溃上报、`init()` 期间的真机
GUI 冒烟（当前只有单元测试与手动验证）。

## 2026-12-10 安装聚合恢复闭环

基线：`90b2948`。

- `VersionDirectoryStage` 在创建 staging 时同步写入并 `force` `.caml-install` 恢复记录，版本发布、
  普通失败和清理路径统一管理记录与目录，目录 fsync 仍为平台相关的 best-effort。
- 后端启动时通过只读游戏位置查询恢复默认、当前和历史目录；已发布目标保留，未发布版本/Modpack
  staging 删除，已提交共享库作为 additive 缓存保留，避免误删可复用库。
- 补充共享库提交后版本发布失败、模拟崩溃未发布、已发布记录恢复及启动遍历游戏位置测试。

验证：`./gradlew test` 通过（148 类 / 685 方法，0 failure/error/skipped）。

当时未实施：Mod 更新与系统临时目录统一恢复、真实断电故障注入、共享库写锁内复制/fsync 拆分。

## 2026-12-10 多实例启动与共享库事务闭环

基线：`7c7ca06`。

- 新增 `GameSessionManager` 和请求级 `LaunchContext`；不同实例可并行启动，同一实例拒绝重复
  启动，`sessionId` 贯穿进程回调、退出、崩溃卡片和语言重建状态。
- `HomeController` 管理多会话状态、任务和崩溃通知队列；`LaunchFormView` 从会话注册表恢复
  启动/运行状态，不再依赖视图局部 `launchTask` 或全局 `launchActive`。
- 新增 `InstallationCoordinator`，统一实例锁 → 共享库写锁的获取顺序，并增加锁超时诊断。
- 共享库事务改为延迟 `materialize()`：下载、外部 installer 和 Modpack 内容操作在锁外完成，
  只有本地库合并、校验和提交持有短时写锁。
- 新增 `SharedLibraryReadLease`；启动准备和 loader 读取基础库时使用读租约，允许多个读取并发，
  阻塞共享库写事务。
- journal、备份、committed 标记和库文件替换执行 `force`；目录 fsync 在平台支持时执行，
  否则 best-effort。loader 与 Modpack 调整为先暂存、后 materialize/校验/发布。
- 补充多实例会话、锁顺序、锁超时、本地快路径、暂存合并、读租约和不提前发布测试。

验证：`./gradlew test` 通过（147 类 / 671 方法，0 failure/error/skipped）。

当时未实施：后端直接 API 的同实例单飞、状态/退出消息按当前语言重新渲染、断电故障注入测试、
共享库写锁内本地复制/fsync 的进一步拆分、非目录文件系统的目录 fsync 保证。

## 2026-12-09 语言重建后保留崩溃卡片

基线：`372207c`。

- `MainView` 将未关闭的崩溃通知纳入 `State` 快照，语言重建后由 `restoreState()` 重新挂载遮罩。
- 关闭卡片时清除通知，后续重建不会重复弹出。
- 补充前端回归测试，覆盖重建恢复与关闭后不恢复两个路径。

验证：`./gradlew test` 通过（144 类 / 658 方法，0 failure/error/skipped）。

当时未实施：崩溃诊断 ZIP/脱敏/重试、崩溃报告结构化解析；语言重建仍未统一保留未保存表单、
任务阶段 key 和旧视图回调。

## 2026-12-09 崩溃诊断链路补强

基线：`127fc68`。

- 合并 stdout/stderr，统一读取整段输出；`GameOutputSignals` 流式累计分类和崩溃信号，
  不再只保留最后 200 行。
- 退出后扫描实际游戏数据目录的 `logs/latest.log`、`logs/debug.log`、本次
  `crash-reports/*.txt` 和 `hs_err_pid*.log`，并处理退出码 0 + 磁盘崩溃报告。
- 映射常见 Windows 原生异常码和 Unix 信号码为 `GAME_CRASHED`，新增
  `crash.rule.nativeCrash`；崩溃标记优先于正常退出标记。
- `GameExitNotice` 携带本次启动实际使用的 `gameDataDirectory`；崩溃卡片提升到
  `MainView`，跨页面显示，并提供打开游戏日志、崩溃报告目录和启动器日志。
- 重新生成 11 份语言 JSON；补充输出顺序、磁盘证据、原生信号、实际数据目录等测试。

验证：`./gradlew test` 通过（144 类 / 657 方法，0 failure/error/skipped）。

当时未实施：脱敏诊断 ZIP、崩溃报告结构化解析（Description/Caused by/Mod 列表）、
修复建议和重试、启动器 Log4j 文件落盘、跨语言重建保留未决崩溃卡片。

## 2026-12-07 打包上下文类型化

基线：`d3ac54d`。

- 新增 `CamlPackagingExtension`（`camlPackaging` 扩展），集中版本、release、JDK、运行时模块、
  目录布局、被分发项目与应用任务路径；`CAMLVersion/build.gradle.kts` 只在需要换项目时配置。
- 新增 `PackagingLayout`：Linux/Windows 产物路径与命名规则只写一次（deb 下划线、rpm 连字符等）。
- 新增 `JdkLocator` 与 `PackagingJdkValueSource`：打包 JDK 的候选发现与 Zulu 25 校验，
  并把解析推迟到任务执行期——没有 Zulu 25 的机器不再连 `./gradlew test` 都无法配置。
- 删除 `caml.packaging.gradle.kts` 里 29 个顶层函数与 54 个 `extra` 键：与 `PackagingSupport`
  重复的 14 个函数（`writeIco`、`copyTree`、`digest`、`appendStepSummary` 等）只保留对象版，
  Windows/冒烟/汇总脚本改为 `extensions.getByType` 取用。
- **Linux 平台脚本保持原样**：`caml.packaging.linux.gradle.kts` 与 `d3ac54d` 逐字节一致，
  `caml.packaging.gradle.kts` 末尾新增「兼容桥」把类型化上下文映射回它读取的 `extra` 键；
  Linux 打包逻辑（任务图、clean 依赖、`dpkg-deb`/`rpmbuild` 配置期检查）由 Linux 负责人维护，
  本轮未改动，`copyExecutable`/`copyTree` 的权限处理也恢复原实现。
- `validatePackageVersion` 归并到 `PackagingSupport`：失败提示改为可复制的带引号命令，
  并说明 PowerShell 5.1 会把 `-PcamlVersion=1.2.3` 拆成两段。
- Windows 侧 `requireWix` 从配置阶段移到 `verifyWix` 任务。
- `deleteReadOnly` 目录树逐层恢复写权限，删不掉即报错。
- `JpackageTask` 增加 `cleanDestination`；Windows app-image 在任务内清空目标，任务因此可增量。
- Windows 的 `smokeTestPackagedApp` 显式依赖 `packageWindowsAppImage`，且 JDK 解析失败时回退系统 JDK。
- `caml-version.properties` 与包版本号同源：`caml.version` 不再单独读 `-PcamlVersion`，
  统一取 `camlPackaging.version`。
- ArchUnit 规则 `versionModuleIsALeaf` 更名为 `versionModuleDoesNotDependOnApplicationModules`。

验证：`./gradlew test` 通过（142 类 / 637 方法，0 failure/error/skipped）；
`packageWindowsPortable "-PcamlVersion=1.0.2"` 与 `smokeTestPackagedApp` 通过并产出
`caml-launcher-1.0.2-1-windows-x64-portable.zip`；无 `-P` 时 `packageWindowsAppImage` 报
`camlVersion 必须是数字和点…当前值：dev`；`-PcamlVersion=1.0.0-beta` 被拒绝；
`stageWindowsZuluNotices`、`printPackagingJdk`、`generateWindowsIcon` 在 `--configuration-cache` 下
命中缓存并可复用。

当时未实施：把打包任务迁到 `:CAMLFront`（插件里仍靠 `appProjectPath` 关联）、
`UpdateService` 是否回迁后端、CI 覆盖率 artifact 补 `CAMLVersion`。

## 2026-12-07 AUR 预发布适配

基线：`88ed554`。

- 新增 `packageLinuxArchive`，生成 `caml-launcher-<版本>-linux-x64.tar.gz`，保留 app-image
  可执行位，并纳入 `packageLinux` 的 `SHA256SUMS.txt`。
- 新增 `packaging/aur/PKGBUILD.in`、`caml-launcher-bin.install`、`update-aur.sh` 和 AUR
  发布说明；PKGBUILD 与安装脚本使用 0BSD。
- `Build` workflow 新增 `aur-package` job，在 Arch 容器中执行 `makepkg` 并上传
  `caml-aur-package` artifact；`release` 依赖该 job，但不自动推送 AUR。
- 更新 README、architecture、package、version、Implement、runtime、roadmap、TODO、DANGER、
  HANDOFF 和文档索引。

验证：`./gradlew test` 通过；`./gradlew packageLinux --configuration-cache -PcamlVersion=1.2.3`
通过；`sha256sum -c` 通过；本机 `makepkg --nodeps --noconfirm --cleanbuild` 生成
`caml-launcher-bin-1.2.3-1-x86_64.pkg.tar.zst`。

当时未实施：AUR 实际上传（注册自 2026-06-15 起多次关闭，2026-07-13 短暂恢复后再次关闭；
截至 2026-12-03 仍无手动开户流程和恢复时间表）；Arch 官方仓库源码包仍需 Package Maintainer
赞助。

## 2026-12-07 更新与打包迁入 CAMLVersion / build-logic

基线：`8ce78e1`。

- 将 `UpdateService`、`UpdateCheckResult` 和更新错误迁入 `CAMLVersion.version.update`；
  `BackendUpdate` 只负责转换为后端稳定错误码。
- 将打包实现迁入 `CAMLVersion/build-logic`，提供 `caml.version`、`caml.build-properties`
  和 `caml.packaging.*` convention plugins。
- 用自定义 Task 替换打包脚本中的 `Exec`/`Sync`/`DefaultTask` 闭包，移除任务执行期
  `Project` 访问；Linux 打包、冒烟、汇总支持 configuration cache。
- 根项目保留 `packageLinux`、`packageWindows`、`collectPackages`、
  `smokeTestPackagedApp` 等同名别名。
- 更新 README、AGENTS、architecture、package、version、Implement、roadmap、TODO、
  HANDOFF、DANGER 文档。

验证：`./gradlew test` 通过；142 个测试类、637 个方法、0 failure/error/skipped；
`packageLinux --configuration-cache`、`smokeTestPackagedApp --configuration-cache`、
`collectPackages --configuration-cache` 通过；`packageWindows --dry-run` 通过。

当时未实施：新版本遮罩按钮动作、更新包下载/签名校验、自更新/回滚、Linux apt/rpm 软件源。

## 2026-12-06 审计修复与文档重写

基线：`7deedcf`。

改动：

- `AuthSession`、`LaunchPlan`、`LaunchCommand`、`GameLaunch` 脱敏；`GameLaunch` 改为类，
  不公开认证会话和完整启动计划；`BackendLaunch.createLaunchPlan` 移除。
- 版本 JSON 缺失 SHA-1 时失败关闭；`map_to_resources` 与 `virtual` 分开处理。
- 未知启动占位符抛出 `launch.placeholderUnresolved`；内容下载缺 SHA-1/MD5 时拒绝。
- `GameProcess.stop()` 增加后代终止、3 秒等待和强制终止；`GameProcess.command()` 脱敏。
- `GameExitClassifier` 对 exit 0 优先判 NORMAL，但保留 crash marker 识别。
- classpath 选项识别补 `--class-path value`、`-classpath=value`。
- 分片下载早期错误关闭响应体；持久化失败 `addSuppressed`；`Error` 不降级为 IOException。
- 整合包实例的实例内容、Mod 图标、启停、更新和内容下载强制 FULL。
- 启动成功后的 `lastInstanceId` 持久化移出 JavaFX 线程。
- 前端默认实例改为数字版本比较；主题 `night` 焦点/边框/危险按钮对比度提高。
- 前端默认值/下载源校验改走 `BackendSettings`/`BackendDownloads` facade。
- ArchUnit 增加前端文件/HTTP/Runtime 和 CAMLVersion 零第三方依赖规则。
- 全面重写 README、AGENTS、CONTRIBUTING、HANDOFF、TODO、DANGER、DIFFER 和 design 文档。

验证：`./gradlew test` 通过；141 个测试类、634 个方法、0 failure/error/skipped。

当时未实施：停止按钮、installer 可信哈希、symlink、journal 断电、并发 refresh、
前端设置回滚、真实客户端矩阵。

## 2026-12-07 无哈希 installer 显式确认

基线：`9947abf`。

- Forge/NeoForge installer 缺少 `.sha1`、OptiFine installer 无哈希时，后端在写入版本目录或
  共享库前暂停，通过 `InstallerApprovalService` 请求前端确认。
- 前端在全局高斯模糊遮罩上显示“停止安装/继续安装”卡片。
- 停止会终止安装，不创建版本、staging 或安装器文件；继续才进入下载/执行。
- OptiFine 在 Forge installer 成功后才安装 base 版本，避免 Forge 确认阶段停止时留下 base。
- 真实客户端冒烟显式自动批准，避免无 UI 环境阻塞。

验证：`./gradlew test` 通过；141 个测试类、637 个方法、0 failure/error/skipped。

## 2026-12-05 ~ 2026-12-06 版本与发布加固

- `CAMLVersion` 统一版本号；`Version` 数字点比较。
- 打包默认 `dev`，未传 `-PcamlVersion` 失败。
- L0.5 发布链路：tag 测试、单一 release、幂等/单调性/tag 指向、latest 控制、校验和回读。
- L1：AUTO/MANUAL、启动/手动检查、GitHub latest、24 小时缓存、提示遮罩、诊断覆盖跳过。

## 2026-12-04 交接基线

- 退出分类、崩溃规则、异常退出卡片。
- 安装 staging、实例锁、共享库事务。
- Java 扫描/托管下载、Linux 五加载器真实客户端冒烟。
- API 七 facade、ArchUnit、CI Linux/Windows 打包。

## 2026-12-03 L0 版本号

- 新增 `CAMLVersion` leaf 模块。
- 关于页、底栏、游戏参数、User-Agent 同源。
- 语言生成器与版本资源生成任务。

## 2026-11 架构整理

- 后端拆分为领域包与七个 facade。
- 前端按页面/控制器/任务分包。
- CAMLUI 结构 CSS 与外部主题令牌。
- CAMLLanguage 只保留 contract/generator/JSON。
- 下载、安装、启动链路补单元/集成测试。

更早的逐提交记录保留在 Git 历史；不再在当前文档维护重复时间线。
