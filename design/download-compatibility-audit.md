# CAML 下载兼容性审计（A01）

> 审计日期：2026-12-21
> 本地基线：`4807fb6a155ebb97c82338cf6bdb1b6cdbfa08a4`（分支 `namelessgod2008`，开始时 `git status --short` 与 `git diff --stat` 均为空）
> JDK：`25.0.5.1`（Oracle GraalVM 25.6.5.1+4.1，build 25.0.5.1+4-LTS-jvmci-25.6-b29）
> 测试平台：Arch Linux `7.3.9-zen1-1-zen` x86_64，Gradle Wrapper 9.8.2，JavaFX 25.0.3；桌面环境 `DISPLAY=:0`、`WAYLAND_DISPLAY=wayland-1`，界面测试由 `FxTestSupport` 调用 `Platform.startup`
> 本步范围：只新增本文件；生产代码、测试代码、语言资源和设计文档均未修改

> 后续状态索引：本文第 1–9 节保留 A01 审计时的基线、环境、统计、入口清单与结论，不改写为当前结果；
> A03 与 R6b 落地后的兼容入口复核见[第 10 节](#10-a03-与-r6b-落地后的兼容入口复核)。

## 1. 结论摘要

当前基线同时存在两条下载通道，二者共用 `FrontendServices.downloadExecutor` 的单线程队列，但完成任务、取消、关闭和页面所有权的语义不同：

- **正式迁移**：版本安装和内容详情安装已经走受管六态任务（`DownloadTask`、`DownloadTaskRunner.startManaged`、`ManagedDownload`、`FrontendServices.startManagedDownload`）。内容安装通过 `ContentInstallTarget` 冻结目录、实例名和隔离模式；两条受管路径都在提交前捕获 `DownloadTaskSnapshot`。任务可在页面销毁后继续运行，页面只停止写 UI。
- **保留公共适配**：`BackendDownloads` 的 13 个旧安装重载、后端旧构造器与下载 setter、独立 `DownloadTask` 构造与直写方法、独立 `DownloadTelemetry()`、通用 `AsyncTaskHandle`，以及前端 `DownloadsViewModel.downloadMod`/`downloadContent`/`installModpack`、`startContentInstall`（String 实例名）和 `startVersionInstallNow` 兼容重载仍需保留公开签名和原有错误语义。
- **内部方法可删**：本基线中唯一有充分证据、且无公开契约的候选是 `DownloadTaskRunner.start(Spec, Start, ...)` 与嵌套接口 `Start`（生产调用 0，测试调用 10，无反射）；删除工作属于后续步骤，本步不删除。
- **延后**：实例管理页的 `updateInstanceMod` 链路仍走 `runDownload` + `AsyncTaskHandle`，且后端 `BackendInstances.updateInstanceMod` 在进入锁后重新读取隔离设置，并新建 `DownloadCancellationToken`；该链路的受管迁移、文件落点冻结和真实取消令牌传递留待后续步骤，本步只登记现状。

四种归类的逐项映射见第 5 节和第 7 节，结果来自当前代码，不表示后续迁移已经完成。

## 2. 检索方式与统计口径

下列命令均在仓库根目录执行；逐条打开匹配处后，把**声明、生产调用、测试调用、方法引用、覆盖/反射**分开统计。命令 2 中的语言资源键名（如 `operation.downloadMod`）和变量名（如 `QueuedDownloadSnapshotTest` 的 `byte[] downloadContent`）不按前端方法调用计数；`CAMLBackend` 的同名方法单独列为后端重载，不并入前端调用。

```bash
git grep -nE 'runDownload|TaskLane.DOWNLOAD|downloadExecutor|LegacyDownloadRun|startManaged|DownloadTaskRunner|new DownloadTask\(' -- CAMLFront/src
git grep -nE '(downloadMod|downloadContent|installModpack|startContentInstall|updateInstanceMod|installAtTarget|startVersionInstallNow)\b' -- '*.java'
git grep -nE 'getDeclared(Method|Field)|newTaskFor|activeManagedDownloadCount|shutdownManagedDownloads' -- CAMLFront/src/test
git grep -nE 'class DownloadTask|class AsyncTaskHandle|class ManagedDownload|record ContentInstallTarget' -- CAMLFront/src/main
```

### 2.1 命令 1 的分类计数

| 检索符号 | 生产声明/内部使用 | 生产外部调用 | 测试调用/覆盖/反射 | 方法引用 | 说明 |
|---|---|---:|---|---|---|
| `runDownload` | `FrontendServices.java:189` 声明；`:191` 转发到 `run(TaskLane.DOWNLOAD, ...)` | 4 处：`ContentDownloadViewModel.java:143,186,218`、`InstanceContentViewModel.java:174` | 42 处 `services.runDownload(...)` 调用；`DownloadLifecycleAcceptanceTest.java:110` 为断言字符串；无反射 | 0 处指向本方法的引用 | 与 A01 T1 一致：内容 ViewModel 3 处，实例内容 ViewModel 1 处 |
| `TaskLane.DOWNLOAD` | `FrontendServices.java:829` 枚举声明；`:191`、`:408` 使用 | 0（由 `runDownload` 间接进入） | 0 | 0 | `run(TaskLane)` 对 DOWNLOAD 走 `submitLegacyDownload`；对 DIRECTORY_SCAN 走独立扫描线程 |
| `downloadExecutor` | `FrontendServices.java:33` 字段、`:92/:94` 构造器注入、`:97-103` 单线程池 | `:264` 受管 `execute`；`:434` 旧通道 `submit`；`:396` lane 选择；`:688` 关闭 | 0 处访问字段；`LegacyDownloadChannelTest.java:593-594`、`ManagedDownloadExecutionTest.java:2003-2004` 通过包内构造器注入测试执行器；`ArchitectureBoundaryTest.java:269` 为规则说明文字 | 不适用 | 全仓库唯一的下载单线程池，名称为 `caml-download-worker` |
| `LegacyDownloadRun` | `FrontendServices.java:84` 登记集合、`:424` 创建、`:738-826` 私有 `Runnable` 实现；`:468,478,670,680` 类型使用 | 0（外部可见性为 private） | 0 | 0 | 旧通道的排队门禁、Future 绑定、shutdown 取消都在该类内 |
| `startManaged` | `FrontendServices.java:206` `startManagedDownload` 声明；`DownloadTaskRunner.java:87` `startManaged` 声明；`DownloadTaskRunner.java:98` 转发 | 2 处 `runner.startManaged`：`ContentDownloadViewModel.java:301`、`VersionInstallViewModel.java:178` | 22 行：`ManagedDownloadExecutionTest` 8 处 `services.startManagedDownload` 调用；`DownloadInstallConfirmationTest:933`、`DownloadTaskIntegrationTest:1800`、`VersionInstallAdviceTest:345` 覆盖 `startManagedDownload`；`DownloadTaskIntegrationTest:1826` 调 `super`；`DownloadTaskIntegrationTest:924`、`ManagedDownloadRunnerTest` 8 处调用 `runner.startManaged`；`ManagedDownloadRunnerTest:72` 为测试方法名 | `DownloadTaskRunner.java:99` 传递 `tasks::register` | 受管路径的实际入口 |
| `DownloadTaskRunner` | 类声明 `DownloadTaskRunner.java:18`、构造器 `:41`；`ContentDownloadViewModel.java:34,49` 与 `VersionInstallViewModel.java:35,52` 持有/创建；`ContentDownloadViewModel.java:295,302`、`VersionInstallViewModel.java:175,179` 使用 `Work`/`Spec` | 2 个实例由 ViewModel 创建；2 个 `startManaged` 调用 | 33 处测试引用，主要集中在 `DownloadTaskRunnerTest`（10 个用例）、`ManagedDownloadRunnerTest`（8 个用例）和 `DownloadTaskIntegrationTest`；无反射 | `Work` 被 lambda 实现；`startManaged` 本身无测试替身覆盖 | 测试还直接调用旧的 `start`，见 `DownloadTaskRunnerTest` |
| `new DownloadTask(` | 声明 2 个构造器：`DownloadTask.java:28`（public）与 `:34`（private）；创建调用 2 处：`DownloadTask.java:50`（`createManaged`）与 `DownloadTaskRunner.java:51`（旧 `start`） | 0（在受管路径中全部通过 `createManaged`） | 12 处测试直接构造：`DownloadTaskTest` 9、`ModDetailDownloadLifecycleTest:1625`、`TasksViewTest:374`、`TasksViewModelTest:41`；无反射 | 0 | 直接构造的是非受管任务，终态直写允许，见第 5.3 节 |

### 2.2 命令 2 的前端后端分开统计

`-- '*.java'` 的命中总数（含声明、内部转发、字符串键和测试变量名）为：前端主源码 44 行、前端测试 42 行、后端主源码 14 行、后端测试 6 行、`CAMLLanguage` 生成器 22 行（均为 `operation.*` 文本键，不计作调用）。去掉字符串键、变量名和内部转发后，实际入口统计如下：

| 符号 | 前端 main 声明 | 前端 main 实际调用 | 前端 test 调用/覆盖 | 后端 main 声明/调用 | 后端 test 调用 | 结论 |
|---|---:|---|---|---|---|---|
| `downloadMod` | 3：`ContentDownloadViewModel.java:116,130`、`DownloadsViewModel.java:175`（主源码另有 3 行 `operation.downloadMod` 键名：`ContentDownloadViewModel.java:143,187,290`） | 3：`ContentDownloadViewModel.java:126`（内部转发）、`:144`（后端调用）、`DownloadsViewModel.java:184` | 3 调用：`InstanceInstallRefreshTest.java:128,278,410`；5 行为语言键名/断言；无覆盖 | `BackendDownloads.java:277,285,294` 声明；`:281,290` 内部转发（实现内 `:299` 调 `modService`） | 0 | 前端 `DownloadsViewModel.downloadMod` 无生产调用，只被 3 个旧测试用作阻塞任务 |
| `downloadContent` | 3：`ContentDownloadViewModel.java:157,172`、`DownloadsViewModel.java:188` | 3：`ContentDownloadViewModel.java:168`（内部转发）、`:235`（后端调用）、`DownloadsViewModel.java:198` | 0 调用；2 行是 `QueuedDownloadSnapshotTest.java:521,523` 的参数名 | `BackendDownloads.java:303,311,320` 声明；`:307,316` 内部转发、`:325` 调 `modService` | 3：`DownloadPolicyIsolationTest.java:314,328,339` | 前端公共/包内兼容方法无生产调用，无前端测试调用 |
| `installModpack` | 3：`ContentDownloadViewModel.java:196,209`、`DownloadsViewModel.java:202`（主源码另有 3 行 `operation.installModpack` 键名：`ContentDownloadViewModel.java:189,219,292`） | 3：`:205`（内部转发）、`:246`（后端调用）、`DownloadsViewModel.java:210` | 0 调用；1 行是 `DownloadTaskIntegrationTest.java:188` 的语言键名 | `BackendDownloads.java:329,337` 声明；`:333` 内部转发（实现内 `:342` 调 `modpackInstaller`） | 0 | 前端旧整合包入口无生产调用，旧测试改用 `startContentInstall` |
| `startContentInstall` | 2：`ContentDownloadViewModel.java:250`、`DownloadsViewModel.java:404` | 2：`ContentDetailViewModel.java:154`、`DownloadsViewModel.java:407` | 14 调用 + 2 覆盖：`ModDetailDownloadLifecycleTest.java:1536`、`DownloadTaskIntegrationTest.java:1960` 为覆盖；其余调用在 `InstanceInstallRefreshTest`（4）、`DownloadTaskIntegrationTest`（6）、`QueuedDownloadSnapshotTest`（4） | 0 | 0 | 这是 String 实例名兼容入口；生产调用仅由未使用的 `ContentDetailViewModel.install` 转到它 |
| `startContentInstallAtTarget` | 2：`ContentDownloadViewModel.java:273`、`DownloadsViewModel.java:410` | 3：`ContentDownloadViewModel.java:270`、`ContentDetailViewModel.java:163`、`DownloadsViewModel.java:414` | 1 调用（`QueuedDownloadSnapshotTest.java:228`）+ 2 覆盖（`ModDetailDownloadLifecycleTest.java:1544`、`DownloadTaskIntegrationTest.java:1968`） | 0 | 0 | 正式内容安装入口；`ModDetailView.java:488` 经 `ContentDetailViewModel.installAtTarget` 进入 |
| `updateInstanceMod` | 2：`HomeViewModel.java:304`、`InstanceContentViewModel.java:170` | 3：`ManageInstancesView.java:294`、`HomeViewModel.java:308`、`InstanceContentViewModel.java:175` | 0 | 1 声明：`BackendInstances.java:391` | 3：`InstanceModUpdateTest.java:45,76,105` | 唯一仍由生产 UI 触发的旧内容更新链；没有前端测试覆盖 |
| `installAtTarget` | 1：`ContentDetailViewModel.java:157` | 1：`ModDetailView.java:488` | 0；由 `ModDetailDownloadLifecycleTest` 通过真实视图间接覆盖 | 0 | 0 | 正式内容安装的完整目标入口 |
| `startVersionInstallNow` | 4：`DownloadsViewModel.java:376,398`、`VersionInstallViewModel.java:159,165` | 5：`DownloadsViewModel.java:378,401`、`VersionInstallViewModel.java:77,162`、`DownloadsView.java:452` | 14 调用 + 1 覆盖：覆盖在 `DownloadInstallConfirmationTest.java:709`；调用在 `MainViewOverlayTest:203`、`DownloadInstallConfirmationTest:718`、`InstanceInstallRefreshTest:235`、`DownloadTaskIntegrationTest`（7）、`QueuedDownloadSnapshotTest`（2）、`VersionInstallAdviceTest`（2） | 0 | 0 | 正式 UI 只调用带显式 `DownloadTaskSnapshot` 的重载（`DownloadsView:452`）；无快照重载为兼容入口 |

补充：`DownloadsViewModel.startVersionInstall`（369-374）与 `VersionInstallViewModel.startVersionInstall`（63-91）在当前前端主源码中均为 0 生产调用，`VersionInstallAdviceTest.java:45,66,93,116,135,252,257` 共 7 处测试调用。设计文档中提到的 UI 入口需要按实际源码区分：`DownloadsView` 先 `checkInstallJava`（304），确认后再捕获快照（439）并调用 `startVersionInstallNow(request, snapshot, ...)`（452）。

### 2.3 命令 3 的测试反射与门禁统计

| 匹配项 | 数量 | 逐项位置与用途 |
|---|---:|---|
| `getDeclaredMethod` | 3 | `ModDetailDownloadLifecycleTest.java:1370` 反射 `ModDetailView.startDownload(ModFile, CamlButton)`；`DownloadTaskIntegrationTest.java:1539` 为通用 `invokeMethod` 辅助方法；`:1592` 反射 `ModDetailView.refreshDownloadState(DownloadTask, CamlButton)` |
| `getDeclaredField` | 12 | `LegacyDownloadChannelTest.java:581` 反射 `FrontendServices.legacyDownloadRuns`；`ModDetailDownloadLifecycleTest.java:1392,1399,1405,1411,1417,1423` 反射 `downloadTaskListeners`、`activeButtonTasks`、`activeContentOperations`、`taskOperations`、`buttonFiles`、`DownloadTask.listeners`，`:1845` 为通用 `readField`；`DownloadTaskStateViewTest.java:629,665` 反射 `stageMarkers` 与通用字段；`TasksViewTest.java:439` 反射 `refreshTimeline`；`DownloadTaskIntegrationTest.java:1529` 为通用 `readField` |
| `newTaskFor` | 1 | `LegacyDownloadChannelTest.java:708`，`PausingCancelExecutor` 重写 `FutureTask.cancel` 以暂停第一次取消，验证关闭门禁；不是生产调用 |
| `activeManagedDownloadCount` | 53 | `LegacyDownloadChannelTest` 1、`ManagedDownloadExecutionTest` 42、`DownloadLifecycleAcceptanceTest` 2、`ManagedDownloadRunnerTest` 8；全部是受管活动集合断言 |
| `shutdownManagedDownloads` | 7 | `LegacyDownloadChannelTest:251`、`ManagedDownloadExecutionTest:518,732,801,1022,1238`、`ManagedDownloadRunnerTest:404`；当前生产代码无调用，只有测试使用 |

### 2.4 命令 4 的类型定位

命令 4 的 `class DownloadTask` 前缀同时匹配了同名前缀类。逐项打开后共 9 个类型声明：

- 本步指定的四类：`ManagedDownload.java:21`、`AsyncTaskHandle.java:14`、`DownloadTask.java:15`、`ContentInstallTarget.java:11`。
- 同一前缀下的相邻类型：`DownloadTaskLifecycle.java:6`、`DownloadTaskTransitions.java:6`、`DownloadTaskPresentation.java:9`、`DownloadTaskList.java:14`、`DownloadTaskRunner.java:18`。
- 没有发现 `ContentInstallTarget`、`DownloadTaskSnapshot` 之外的额外安装目标类型；没有 `module-info.java`，因此不存在 JPMS `exports` 声明，模块边界由 Gradle 源码依赖和 `ArchitectureBoundaryTest` 约束。

## 3. 四组调用链追踪

### 3.1 实例管理页的旧 Mod 更新链（延后迁移）

两个页面都会创建 `ManageInstancesView`：`HomeView.java:90`（`showInstanceMods`）和 `InstancesView.java:192`（路由 `MODS`）。前者通过 `HomeView.setSubPage` 使用 `PageNavigator.Retention.DISPOSE`（`HomeView.java:114-120`），后者通过 `InstancesView.setContentPage` 进入同一保留策略（`InstancesView.java:207-212`）；`PageNavigator` 在离开时调用 `PageLifecycle.dispose()`（`PageNavigator.java:76-79`、`105-124`）。

实际写入任务与查询任务的区分：

- 查询句柄：`ManageInstancesView.java:47` 的 `updateTask` 只由 `loadUpdates()` 在 `:252-264` 赋值为 `controller.checkInstanceModUpdates(...)`，并在 `loadInstance()` 的 `:141-145` 被取消，最后在 `dispose()` 的 `:376-382` 清空。它属于查询/扫描，不是安装写入。
- 实际写入：`ManageInstancesView.java:291-307` 的 `updateMod(ModRow, InstanceModUpdate)` 先禁用行按钮，再调用 `scope.track(controller.updateInstanceMod(...))`（`:294`）。成功回调仅在 `!scope.isClosed()` 时调用 `loadInstance()`（`:297-300`）；失败回调同样在关闭保护下恢复按钮并显示错误（`:302-305`）。
- 链路：`ManageInstancesView.updateMod` -> `HomeViewModel.updateInstanceMod`（`HomeViewModel.java:304-311`）-> `InstanceContentViewModel.updateInstanceMod`（`InstanceContentViewModel.java:170-178`）-> `FrontendServices.runDownload`（`InstanceContentViewModel.java:174`，经 `FrontendServices.java:189-192`、`:392-414`）-> `BackendInstances.updateInstanceMod`（`BackendInstances.java:391-463`）。

关键事实：

- `InstanceContentViewModel.updateInstanceMod` 只把 `DownloadListener` 传给后端（`InstanceContentViewModel.java:175-176`），没有捕获 `DownloadTaskSnapshot`，也没有向前端传入 `DownloadCancellationToken`。
- `BackendInstances.updateInstanceMod` 在 `InstanceInstallLock` 内调用 `configuredIsolation()` 重新读取 `SettingsService.versionIsolationMode()`（`BackendInstances.java:403-407`），再由 `InstanceInspector.dataDirectory(...).resolve("mods")` 解析落点（`:406-407`）；这不是提交时冻结的安装目标。
- 真正下载到 staging 时，后端创建的是 `new DownloadCancellationToken()`（`BackendInstances.java:441`），没有接收前端 `AsyncTaskHandle` 对应的取消令牌；关闭页面只会取消 `AsyncTaskHandle` 的 Future 并中断工作线程，后端是否在下一次读取时响应取决于 I/O/中断行为。成功/失败/回滚和设置回写位于 `:443-454`。
- 管理页关闭后不会再更新 UI：`ViewScope.close()` 逆序执行 `task::cancel`（`ViewScope.java:63-72`），`AsyncTaskHandle.cancel()` 会 `completion.cancel(true)` 并 `running.cancel(true)`（`AsyncTaskHandle.java:38-45`）；`ManageInstancesView` 的回调还额外检查 `!scope.isClosed()`。因此页面关闭可以阻止回调写 UI，但不能保证后端的整个磁盘发布过程已经停止。

### 3.2 `DownloadsViewModel` 三个 `AsyncTaskHandle` 入口及对应重载

`DownloadsViewModel` 对外暴露三个返回 `AsyncTaskHandle<ModDownloadResult>` 的旧方法；它们都转发到 `ContentDownloadViewModel` 的包内/私有重载，并在入口处捕获 `DownloadTaskSnapshot`：

1. `DownloadsViewModel.downloadMod`（`DownloadsViewModel.java:175-186`）-> `ContentDownloadViewModel.downloadMod`（`:116-155`）：公开重载在 `:125` 捕获快照，私有重载把布尔 `fullVersionIsolation` 转为 `VersionIsolationMode`（`:140-142`），调用 `context.runDownload`（`:143`），工作体调用 `BackendDownloads.downloadMod(..., snapshot, listener, token)`（`:144-152`）。
2. `DownloadsViewModel.downloadContent`（`:188-200`）-> `ContentDownloadViewModel.downloadContent`（`:157-194`）：在 `:167` 捕获快照，`:183-185` 映射隔离模式，`:186` 进入 `runDownload`，工作体 `downloadContentNow`（`:226-237`）调用 `BackendDownloads.downloadContent(..., snapshot, listener, token)`（`:235`）。
3. `DownloadsViewModel.installModpack`（`:202-217`）-> `ContentDownloadViewModel.installModpack`（`:196-224`）：在 `:204` 捕获快照，`:218` 进入 `runDownload`，工作体 `installModpackNow`（`:239-248`）调用 `BackendDownloads.installModpack(..., snapshot, listener, token)`（`:246`）；成功包装器在 `DownloadsViewModel.java:210-216` 通知 `onInstanceInstalled` 后再调用调用方成功回调。

这三个入口均不产生 `DownloadTask` 六态记录，也不进入 `DownloadTaskList`。它们没有页面所有权：页面的 `ViewScope` 只能取消调用方持有的 `AsyncTaskHandle`，不能从 `FrontendServices` 活动集合找到它们。当前生产调用为 0；`InstanceInstallRefreshTest` 通过 `downloadsViewModel().downloadMod(...)` 在共享单线程队列中制造阻塞（`:128,278,410`），以便观察后续 `startContentInstall` 安装的排队/刷新行为。

### 3.3 `DownloadTaskRunner` 的旧 `start` 与受管 `startManaged`

- 旧路径 `DownloadTaskRunner.start`（`DownloadTaskRunner.java:45-85`）：
  - 构造 `new DownloadTelemetry()`（`:49`）、`new DownloadCancellationToken()`（`:50`）、`new DownloadTask(...)`（`:51`）并在 `tasks.register(task)`（`:53`）登记。
  - 调用 `Start<T>.start(telemetry, token, onSuccess, onError)`（`:57-65`）；`Start<T>` 接口定义在 `:27-31`，其实现返回 `AsyncTaskHandle<?>`。
  - 成功/失败回调通过 `completeAndRun`/`failAndRun` 直接写 `task.complete()` 或 `task.fail(message)`（`:59-65`、`:102-112`）；成功/失败后再调用业务回调，并合并监听器与业务回调异常（`:135-167`）。
  - 启动同步抛错时在 `:66-75` 调用 `task.fail(ErrorText.translate(error))` 后重新抛出；正常返回后 `task.attach(running::cancel)`（`:76`），若 `running.isCancelled() && task.isRunning()` 则 `task.markCancelled()`（`:77-80`）；随后调用 `onStarted`（`:81-83`）。
  - 生产调用 0；`DownloadTaskRunnerTest.java` 10 个用例调用 10 次。`Start` 无生产调用，`completeAndRun`/`failAndRun`/`runTerminalWrite` 是该路径的私有辅助方法，属于后续可删候选，本步不动。
- 受管路径 `DownloadTaskRunner.startManaged`（`:87-100`）：
  - `DownloadTask.createManaged`（`DownloadTask.java:46-55`）创建 `QUEUED` 任务、受管生命周期和禁用直写的 `DownloadTelemetry(lifecycle, false)`（`:48`）。
  - `Work<T>.run(DownloadListener, DownloadCancellationToken)`（`DownloadTaskRunner.java:33-37`）由 `supplier` 包装为 `work.run(managed.task().telemetry(), managed.control().executionToken())`（`:96-97`）。
  - 转发给 `FrontendServices.startManagedDownload(managed, operation, supplier, onSuccess, onError, onStarted, tasks::register)`（`:98-99`）。生产调用 2 处（`ContentDownloadViewModel.java:301`、`VersionInstallViewModel.java:178`），测试直接调用 9 处；无反射。
- 独立 `DownloadTask` 的创建与终态：
  - public 构造器 `DownloadTask.java:28-33` 使用 `telemetry.lifecycle()`、`managed=false`，初始状态来自 `new DownloadTelemetry()` 的 `RUNNING`；`token()` 对非受管任务返回可写令牌（`:69-75`），`attach` 绑定取消动作（`:113-124`），`cancel` 使用该动作或取消令牌（`:126-148`）。
  - `complete()`、`fail(String)`、`markCancelled()`（`:150-170`）只允许非受管任务，受管任务会被 `ensureDirectTerminalWriteAllowed`（`:194-199`）拒绝；`dispatchTerminalOnce`（`:180-192`）在生命周期锁内只派发一次监听器并清空取消动作。
  - 受管任务只能通过 `DownloadTask.Control` 改变状态：`createManaged` 在 `:46-55` 创建并绑定 `Control`，`token()` 对受管任务抛异常（`:69-75`），`attach` 与直写方法也抛异常。`Control.tryStart`（`:268-271`）负责 `QUEUED -> RUNNING`；`requestCancel`（`:273-275`）经 `transitionCancel`（`:281-328`）在 `QUEUED` 直接取消、在 `RUNNING` 进入 `CANCELLING` 并置位令牌；`trySucceed`（`:330-348`）、`tryFail`（`:365-384`）、`tryCancelAfterExit`（`:401-419`）、`reject`（`:436-455`）和 `cancelQueuedFallback`（`:471-484`）构成受管终态/取消裁决；`DownloadTaskTransitions.java:10-26` 是唯一允许转换表。

### 3.4 `FrontendServices` 的 DOWNLOAD lane、活动登记、旧 FX 投递与关闭

- 公共入口：`runDownload`（`FrontendServices.java:189-192`）-> `run(TaskLane.DOWNLOAD, ...)`（`:392-414`）。`run` 先把 lane 映射到执行器（`:395-404`）；`DIRECTORY_SCAN` 在 `:405-407` 转 `submitDirectoryScan`，`DOWNLOAD` 在 `:408-411` 转 `submitLegacyDownload`，其余 lane 才走通用 `submit`（`:412-413`）。`TaskLane.DOWNLOAD` 的 `FailureMode.REPORT`、`fatal=false` 定义在 `:829`。
- 旧通道提交与物理提交点：`submitLegacyDownload`（`:416-455`）在 `downloadChannelLock` 内检查 `downloadChannelShutdown` 并登记 `legacyDownloadRuns`（`:426-431`），随后在 **`:434 downloadExecutor.submit(run)`** 提交 `LegacyDownloadRun`；`RejectedExecutionException` 或运行时/Error 会撤销登记并取消/抛出（`:435-443`）。`LegacyDownloadRun.run`（`:756-762`）先通过 `tryStartLegacyDownload`（`:468-476`）确认通道仍开放且仍在集合中，否则 `denyStart` 并 `completion.cancel(false)`；启动后执行 `execute(supplier, completion)`。旧通道的 `newTask`（`:527-547`）在 `Platform.runLater` 投递成功前检查 `task.isCancelled()`，错误路径经 `handleFailure`/`notifyError`（`:105-116`、`:549-578`）；`whileDownloadChannelOpen`（`:457-466`）在关闭后阻断成功/失败业务回调。旧 FX 投递还出现在 `sendLog`（`:177-183`）和 `reportError`（`:632-646`）。
- 受管登记与物理提交点：`submitDownloadTask`（`:194-204`）和 `startManagedDownload`（`:206-233`）先经过 `createManagedDownload`（`:235-242`）绑定 `download::handleCancelResult`，再由 `submitManagedDownload`（`:244-279`）在锁内检查 `managedDownloadsShutdown`/状态并加入 `activeManagedDownloads`（`:246-255`），然后在 **`:264 downloadExecutor.execute(download.futureTask())`** 提交受管 `FutureTask`。拒绝路径区分 `ALREADY_CANCELLED`、`REJECTED`，并清理活动集合（`:257-278`）。
- 活动集合含义：`activeManagedDownloads`（`:83`）持有已提交且尚未终结的受管下载；`activeManagedDownloadCount()`（`:309-313`）返回其大小，**不是累计任务总数**，不包含旧通道。`ManagedDownload.finishTerminal`（`ManagedDownload.java:365-384`）在安排 FX 交付前先移除活动记录；提交失败/拒绝路径也会移除。旧通道没有公开任务计数，`legacyDownloadRuns`（`:84`）只在内部用于关闭门禁，`completion.whenComplete` 时撤销登记（`:453`），全量关闭时清空（`:675-676`）。界面可见的受管任务总数由 `DownloadTaskList.tasks()`（`DownloadTaskList.java:15`）维护，注册点为 `DownloadTaskRunner` 的 `tasks.register`（`:53`、`:99`），旧通道不注册到该列表。
- 受管启动门禁与 FX 交付：`ManagedDownload.runWork`（`ManagedDownload.java:227-266`）在 worker 上先调用 `services.tryStartManagedDownload(this)`（`FrontendServices.java:290-297`），成功后 `control.tryStart()` 才进入工作体；失败则排队取消或收口终态。终态 `finishTerminal`（`:365-384`）先在 FX 线程或 `Platform.runLater` 安排交付；`deliver`（`:386-397`）若发现 `isManagedDownloadsShutdown()` 直接返回，否则先 `control.dispatchTerminalOnce()` 再执行成功/失败业务回调。`DownloadTask.dispatchTerminalOnce` 保证监听器只派发一次（`DownloadTask.java:180-192`）。
- 两种关闭入口：
  - `shutdownManagedDownloads()`（`FrontendServices.java:281-288`）：只置 `managedDownloadsShutdown=true`，复制并取消 `activeManagedDownloads`；不置 `downloadChannelShutdown`，不清 `legacyDownloadRuns`，不关闭 `downloadExecutor`。当前生产调用 0，仅测试使用 7 处。
  - `shutdown()`（`:648-666`）-> `shutdownDownloadChannel()`（`:668-690`）：锁内同时置 `downloadChannelShutdown` 和 `managedDownloadsShutdown`，复制受管/旧集合并清空旧集合；锁外先取消受管任务（`:679`），再取消旧任务（`:680-686`），`finally` 中执行 `downloadExecutor.shutdown()`（`:688`）；随后关闭目录扫描和其他线程池，最后只等待设置执行器最多 5 秒（`:657-665`）。`MainViewModel.shutdown()` 在 `:240-260` 调用它。

## 4. 两种关闭顺序与场景预期

### 4.1 关闭方式 A：`shutdownManagedDownloads()`

```text
shutdownManagedDownloads()
  -> lock(downloadChannelLock)
       managedDownloadsShutdown = true
       active = copy(activeManagedDownloads)
  -> cancelManagedDownloads(active)
       -> ManagedDownload.cancelFromShutdown() -> cancelForced()
          -> control.requestCancel()
             QUEUED  -> CANCELLED（token.cancel；不进入工作体）
             RUNNING -> CANCELLING（token.cancel；不重复信号）
          -> applyForcedCancelResult()
             queued  -> futureTask.cancel(false)；finishTerminal(CANCELLED)
             running -> futureTask.cancel(true)；等待 worker 退出后再按实际结果终结
  -> 受管终态交付：deliver() 先检查 isManagedDownloadsShutdown()，若已关闭则
     保留终态并直接返回（不派发终态监听器/业务回调）
```

该方式不触及旧通道，旧任务仍可提交/执行/回调和完成；受管新提交会返回 `ALREADY_CANCELLED` 或被 `rejectBeforeStart` 处理。证据：`ManagedDownloadExecutionTest.shutdownBeforePendingFxDeliverySuppressesUiButKeepsTerminalState`（493-524）、`submissionAfterShutdownCancelsWithoutStartedCallback`（396-424）、`LegacyDownloadChannelTest.managedOnlyShutdownDoesNotSuppressLegacyCallbacks`（249-285）。

### 4.2 关闭方式 B：`shutdown()`

```text
shutdown()
  -> shutdownDownloadChannel()
       -> lock(downloadChannelLock)
            downloadChannelShutdown = true
            managedDownloadsShutdown = true
            managed = copy(activeManagedDownloads)
            legacy = copy(legacyDownloadRuns)
            legacyDownloadRuns.clear()
       -> cancelManagedDownloads(managed)          [先]
       -> for LegacyDownloadRun: cancelFromShutdown() [后]
            cancelled = true；completion.cancel(false)
            future != null 且未取消过 -> future.cancel(true)
       -> finally: downloadExecutor.shutdown()
  -> shutdownDirectoryScans()                       [独立扫描通道]
  -> shutdownNow 其他线程池；等待 settingsExecutor 最多 5 秒
```

关键顺序：两条提交入口在同一把 `downloadChannelLock` 下同时关闭；管理任务先取消，旧任务随后取消，最后关闭单线程执行器。`downloadExecutor.shutdown()` 不会中断已经进入清理的工作体，已排队任务由取消标记/Future 取消和 `tryStartLegacyDownload`/`tryStartManagedDownload` 门禁阻止。证据：`LegacyDownloadChannelTest.fullShutdownClosesBothSubmissionEntrancesAtomically`（97-99）、`shutdownCompletesQueuedLegacyHandleAsCancelled`（102-134）、`shutdownCancelsRunningLegacyHandleWithoutLateSuccess`（137-165）、`shutdownBeforeLegacyFutureBindingCompletesHandle`（167-220）；`ManagedDownloadExecutionTest.fullShutdownPreservesLegacyDownloadShutdownSemantics`（1040-1095）、`shutdownCancelsRunningAndQueuedTasksWithoutWaitingForWorkerExit`（697-752）、`shutdownAndPublicCancellationSendOneEffectiveSignal`（754-845）。

### 4.3 四种场景的预期

| 场景 | 仅受管关闭 `shutdownManagedDownloads()` | 全量关闭 `shutdown()` |
|---|---|---|
| 关闭前已完成，但 FX 尚未运行 | 任务已进入终态并移出活动集合（`ManagedDownload.finishTerminal`）；排队的 `deliver` 因 `managedDownloadsShutdown` 直接返回，终态保留，监听器与成功/失败业务回调均不执行；见 `shutdownBeforePendingFxDeliverySuppressesUiButKeepsTerminalState`（493-524） | 同一受管行为；旧任务若已完成但回调仍在 FX 队列，`downloadChannelShutdown` 使 `whileDownloadChannelOpen` 返回 false，回调被抑制；见 `LegacyDownloadChannelTest:229-246`、`ManagedDownloadExecutionTest:493-524` |
| 已排队 | `control.requestCancel` 将 `QUEUED -> CANCELLED`，`futureTask.cancel(false)`，工作体不进入，终态交付被关闭标志抑制；新提交返回 `ALREADY_CANCELLED`；见 `ManagedDownloadExecutionTest:697-845` | 受管同上；旧 `LegacyDownloadRun` 由 `cancelFromShutdown` 取消 Future，`run()` 的通道门禁拒绝启动，排队任务即使被 worker 取出也不会执行；见 `LegacyDownloadChannelTest:81-134`、`385-449` |
| 正在清理 | `RUNNING -> CANCELLING`，`futureTask.cancel(true)` 只发一次中断；重复取消返回 `IGNORED`；worker 退出后按实际结果：正常返回 `SUCCEEDED`、取消类异常 `CANCELLED`、独立失败 `FAILED`；终态交付受关闭标志抑制。见 `ManagedDownloadExecutionTest:697-845`、`245-356` | 受管同左，且 `downloadExecutor.shutdown()` 不 `shutdownNow()`，不再次中断清理线程；旧运行任务被中断，迟到返回被已取消的 completion 丢弃，`whileDownloadChannelOpen` 阻止迟到回调；见 `ManagedDownloadExecutionTest:943-1037`、`1040-1095`，`LegacyDownloadChannelTest:137-165` |
| 提交抛错 | 若提交时 `managedDownloadsShutdown` 已置位，返回 `ALREADY_CANCELLED`；`RejectedExecutionException` 在受管分支会转 `FAILED` 并回报错误（非关闭路径）；`RuntimeException`/`Error` 先清理活动集合、失败收口并原样抛出；`register` 回调抛错也走 `failBeforeSubmitPreserving`。见 `ManagedDownloadExecutionTest:562-695`、`847-...`、`1524-1552`；`FrontendServices.java:244-279`、`:702-708` | 受管同左；旧通道在通道关闭后返回 `AsyncTaskHandle.cancelled()`，执行器拒绝/抛出时先撤销登记再取消或重抛；`LegacyDownloadChannelTest:223-226`、`536-578` 用反射断言无 `legacyDownloadRuns` 泄漏；`fullShutdownClosesBothSubmissionEntrancesAtomically` 验证竞态提交不会漏入；`ManagedDownloadExecutionTest:1604-1652` 验证投影错误不会让旧通道保持开放 |

## 5. 入口审计表

表头字段与 A01 要求一致；行号均为当前 SHA。`页面关闭效果` 指页面销毁/隐藏时该入口自身是否取消或阻止真实任务，而不是调用方另行调用 `cancel()` 的效果。

### 5.1 版本与内容安装入口重载

| 完整签名 | 可见性 | 调用方及行号 | 测试/反射 | 读取的设置 | 令牌来源 | 页面关闭效果 | 返回值 | 异常/取消语义 | 处置 | 验收用例 |
|---|---|---|---|---|---|---|---|---|---|---|
| `DownloadsViewModel.startVersionInstallNow(InstallRequest, DownloadTaskSnapshot, Consumer<DownloadTask>)` | public | `DownloadsView.java:452` | `DownloadInstallConfirmationTest:709,718`；`DownloadTaskIntegrationTest:630,679,741` | 调用方先捕获快照（`DownloadsView.java:403,439`）；`VersionInstallViewModel.java:171-174` 读取隔离设置 | 受管 `Control.executionToken()` | 无页面取消；任务留给 `DownloadTaskList` 和任务页 | void，成功通过 `onStarted` 返回 `DownloadTask` | `Objects.requireNonNull` 校验 request/snapshot；取消走六态；失败经 `ManagedDownload` 回调 | 正式迁移 | `DownloadInstallConfirmationTest`、`DownloadTaskIntegrationTest`、`QueuedDownloadSnapshotTest`、A01-T1 |
| `DownloadsViewModel.startVersionInstallNow(InstallRequest, Consumer<DownloadTask>)` | public | 0 生产调用 | `DownloadTaskIntegrationTest:1101,1136,1219,1297`；`MainViewOverlayTest:203`；`InstanceInstallRefreshTest:235`；`QueuedDownloadSnapshotTest:120,169`；`VersionInstallAdviceTest:78,103` | 经 `VersionInstallViewModel.java:159-163` 在入队前捕获快照；隔离设置同显式重载 | 受管 `Control.executionToken()` | 无页面取消 | void，回调返回任务 | 保留版本快照兼容语义；无显式快照时自行捕获 | 保留公共适配 | `VersionInstallAdviceTest`、`DownloadTaskIntegrationTest` |
| `DownloadsViewModel.startVersionInstall(InstallRequest, Consumer<DownloadTask>, Consumer<JavaCompatibilityCheck>, Consumer<String>)` | public | 0 生产调用 | `VersionInstallAdviceTest:45,66,93,116,135,252,257`（7 处） | `VersionInstallViewModel.java:68` 捕获初快照，`:161` 在检查后重新捕获；`:204-207` 检测来源修订变化 | 启动成功后受管 `Control.executionToken()` | 无页面取消；Java 检查任务由 `VersionInstallViewModel` 管理 | void，成功/警告/错误通过回调 | 来源变化以 `onCheckError` 上报；Java 检查失败不提交 | 保留公共适配 | `VersionInstallAdviceTest` |
| `VersionInstallViewModel.startVersionInstallNow(InstallRequest, DownloadTaskSnapshot, Consumer<DownloadTask>)` | package-private | `DownloadsViewModel.java:398-401`；`VersionInstallViewModel.java:159-163` | 经公共入口间接覆盖 | `launchSettings.fullVersionIsolation()`（`:171-174`） | 受管 `Control.executionToken()` | 无页面取消 | void | `request`/`snapshot` 非空校验（`:168-169`）；`runner.startManaged` | 正式迁移 | `DownloadInstallConfirmationTest`、`DownloadTaskIntegrationTest` |
| `VersionInstallViewModel.startVersionInstallNow(InstallRequest, Consumer<DownloadTask>)` | package-private | `DownloadsViewModel.java:378`；`VersionInstallViewModel.java:77` | 经公共入口间接覆盖 | `:161` 捕获快照；隔离设置同左 | 受管 `Control.executionToken()` | 无页面取消 | void | 兼容无快照入口，入队前捕获 | 保留公共适配 | `VersionInstallAdviceTest` |
| `VersionInstallViewModel.startVersionInstall(InstallRequest, Consumer<DownloadTask>, Consumer<JavaCompatibilityCheck>, Consumer<String>)` | package-private | `DownloadsViewModel.java:369-373` | 经 `DownloadsViewModel.startVersionInstall` 及 7 个测试调用 | `:68`、`:161`、`:204-207` | 受管 | 无页面取消 | void | Java 检查代次由 `GenerationGuard` 控制；来源过期走错误回调 | 保留公共适配 | `VersionInstallAdviceTest` |
| `DownloadsViewModel.startContentInstall(ModContentType, ModFile, String, Consumer<ModDownloadResult>, Consumer<String>)` | public | 0 生产调用 | `InstanceInstallRefreshTest:145,296,362,426`；`DownloadTaskIntegrationTest:539,567,745,807,1346,1390`；`QueuedDownloadSnapshotTest:129,248,323,544` | `ContentDownloadViewModel.java:253-269` 读取当前 `LaunchSettings`：无目录直接 `onError` 并返回 null；空白实例规范化后走异步失败；合法值创建 `ContentInstallTarget` | 受管 `Control.executionToken()` | 无页面取消 | `DownloadTask` 或 null | 无目录同步报错（`:254-259`）；实例名空白保持异步校验兼容；失败/取消六态 | 保留公共适配 | `DownloadTaskIntegrationTest`（含 `legacyStringInstallEntryKeepsNoDirectoryErrorAndAsyncInstanceValidation`）、`InstanceInstallRefreshTest` |
| `DownloadsViewModel.startContentInstallAtTarget(ModContentType, ModFile, ContentInstallTarget, Consumer<ModDownloadResult>, Consumer<String>)` | public | `ContentDetailViewModel.java:163` | 经 `ModDetailView` 真实控件测试；`QueuedDownloadSnapshotTest:228` | 不读设置；使用调用方目标 | 受管 `Control.executionToken()` | 无页面取消 | `DownloadTask` | `target` 非空校验（`ContentDownloadViewModel.java:279`）；六态 | 正式迁移 | `ModDetailDownloadLifecycleTest`、`QueuedDownloadSnapshotTest`、`DownloadTaskIntegrationTest`、A01-T2 |
| `ContentDetailViewModel.install(ModFile, String, Consumer<ModDownloadResult>, Consumer<String>)` | public | 0 生产调用 | 0 直接测试调用 | 由 `DownloadsViewModel.startContentInstall` 读取当前设置 | 受管 | 无页面取消 | `DownloadTask` | 兼容 String 实例名语义 | 保留公共适配 | 通过 `DownloadsViewModel` 兼容用例间接覆盖 |
| `ContentDetailViewModel.installAtTarget(ModFile, ContentInstallTarget, Consumer<ModDownloadResult>, Consumer<String>)` | public | `ModDetailView.java:488` | `ModDetailDownloadLifecycleTest`、`DownloadTaskIntegrationTest` 真实视图夹具 | 不读设置；目标由 `currentInstallTarget` 冻结（`ContentDetailViewModel.java:102-124`） | 受管 `Control.executionToken()` | 无页面取消；`ModDetailView.dispose` 只移除监听和操作记录（`ModDetailView.java:638-651`） | `DownloadTask` 或 null（已释放） | 页面已释放时返回 null（`:160-162`）；任务继续运行 | 正式迁移 | `ModDetailDownloadLifecycleTest`、`DownloadTaskIntegrationTest`、A01-T2 |
| `ContentDownloadViewModel.startContentInstall(ModContentType, ModFile, String, Consumer<ModDownloadResult>, Consumer<String>)` | package-private | `DownloadsViewModel.java:407` | 经 `DownloadsViewModel` 间接覆盖；`ModDetailDownloadLifecycleTest:1536` 为测试子类覆盖 | 同 `ContentDownloadViewModel.java:253-269` | 受管 | 无页面取消 | `DownloadTask` 或 null | 与公共兼容入口相同 | 保留公共适配 | `DownloadTaskIntegrationTest`、`InstanceInstallRefreshTest` |
| `ContentDownloadViewModel.startContentInstallAtTarget(ModContentType, ModFile, ContentInstallTarget, Consumer<ModDownloadResult>, Consumer<String>)` | package-private | `DownloadsViewModel.java:414`；`ContentDownloadViewModel.java:270` | `ModDetailDownloadLifecycleTest:1544`、`DownloadTaskIntegrationTest:1968` 覆盖 | 不读设置；`startContentInstallWork`（`:284-310`）在 `:294` 捕获 `DownloadTaskSnapshot` | 受管 `Control.executionToken()` | 无页面取消 | `DownloadTask` | 通过 `runner.startManaged` 启动；六态 | 正式迁移 | `ModDetailDownloadLifecycleTest`、`QueuedDownloadSnapshotTest`、`DownloadTaskIntegrationTest` |
| `ContentDownloadViewModel.downloadMod(ModFile, Path, String, boolean, DownloadListener, DownloadCancellationToken, Consumer<ModDownloadResult>, Consumer<String>)` | package-private | `DownloadsViewModel.java:184` | 经 `InstanceInstallRefreshTest:128,278,410` 的公共入口间接覆盖 | 布尔 `fullVersionIsolation` 参数；`:125` 捕获 `DownloadTaskSnapshot` | 调用方传入 `DownloadCancellationToken` | 调用方持有 `AsyncTaskHandle`；页面需自行取消 | `AsyncTaskHandle<ModDownloadResult>` | 走 `runDownload`；取消为 `AsyncTaskHandle.cancel()` 加调用方令牌 | 保留公共适配 | `InstanceInstallRefreshTest`（阻塞夹具）、A01-T4 |
| `ContentDownloadViewModel.downloadContent(ModContentType, ModFile, Path, String, boolean, DownloadListener, DownloadCancellationToken, Consumer<ModDownloadResult>, Consumer<String>)` | package-private | `DownloadsViewModel.java:198` | 0 前端测试直接调用 | 布尔 `fullVersionIsolation`；`:167` 捕获快照 | 调用方令牌 | 调用方持有句柄 | `AsyncTaskHandle<ModDownloadResult>` | 同 `downloadMod` | 保留公共适配 | 基线构建/架构测试；待后续兼容验证 |
| `ContentDownloadViewModel.installModpack(ModFile, Path, String, DownloadListener, DownloadCancellationToken, Consumer<ModDownloadResult>, Consumer<String>)` | package-private | `DownloadsViewModel.java:210` | 0 前端测试直接调用 | `:204` 捕获快照；不读 `LaunchSettings` | 调用方令牌 | 调用方持有句柄 | `AsyncTaskHandle<ModDownloadResult>` | 成功包装器在 `DownloadsViewModel.java:210-216` 通知实例安装回调；同旧 `runDownload` | 保留公共适配 | 基线构建/架构测试；当前旧整合包测试改用 `startContentInstall` |
| `DownloadsViewModel.downloadMod(ModFile, Path, String, boolean, DownloadListener, DownloadCancellationToken, Consumer<ModDownloadResult>, Consumer<String>)` | public | 0 生产调用 | 3 调用：`InstanceInstallRefreshTest:128,278,410` | 布尔隔离参数 + 入口快照 | 调用方令牌 | 调用方持有句柄 | `AsyncTaskHandle<ModDownloadResult>` | 旧通道共享单线程队列；不产生 `DownloadTask` | 保留公共适配 | `InstanceInstallRefreshTest`、`DownloadLifecycleAcceptanceTest` |
| `DownloadsViewModel.downloadContent(ModContentType, ModFile, Path, String, boolean, DownloadListener, DownloadCancellationToken, Consumer<ModDownloadResult>, Consumer<String>)` | public | 0 生产调用 | 0 | 布尔隔离参数 + 入口快照 | 调用方令牌 | 调用方持有句柄 | `AsyncTaskHandle<ModDownloadResult>` | 同上 | 保留公共适配 | 基线构建/架构测试 |
| `DownloadsViewModel.installModpack(ModFile, Path, String, DownloadListener, DownloadCancellationToken, Consumer<ModDownloadResult>, Consumer<String>)` | public | 0 生产调用 | 0 | 入口快照 | 调用方令牌 | 调用方持有句柄 | `AsyncTaskHandle<ModDownloadResult>` | 成功后通知 `onInstanceInstalled`（`:210-216`） | 保留公共适配 | 基线构建/架构测试 |
| `InstanceContentViewModel.updateInstanceMod(Path, String, String, ModFile, DownloadListener, Consumer<ModDownloadResult>, Consumer<String>)` | package-private | `HomeViewModel.java:308`；最终由 `ManageInstancesView.java:294` 触发 | 0 前端测试直接调用；后端由 `InstanceModUpdateTest` 覆盖 | 前端不读 `LaunchSettings`；后端在 `BackendInstances.java:405` 重新读取隔离 | 无令牌参数；后端在 `:441` 新建令牌 | `ManageInstancesView` 通过 `scope.track` 取消句柄；关闭后回调被阻止，不取消后端新建令牌 | `AsyncTaskHandle<ModDownloadResult>` | `runDownload`；后端回调/中断取消语义见 3.1 | 延后（A02/A03） | `InstanceModUpdateTest`、`InstanceInstallRefreshTest`、A01-T3 |
| `HomeViewModel.updateInstanceMod(...)`（同 `InstanceContentViewModel.updateInstanceMod` 参数） | public | `ManageInstancesView.java:294` | 0 前端测试直接调用 | 同上 | 同上 | 同上 | `AsyncTaskHandle<ModDownloadResult>` | 仅委托，不新增语义 | 延后（调用方迁移后保留或收拢） | `InstanceModUpdateTest`、`InstanceInstallRefreshTest`、A01-T3 |

### 5.2 `FrontendServices` 通道、登记与关闭入口

| 完整签名 | 可见性 | 调用方及行号 | 测试/反射 | 读取的设置 | 令牌来源 | 页面关闭效果 | 返回值 | 异常/取消语义 | 处置 | 验收用例 |
|---|---|---|---|---|---|---|---|---|---|---|
| `<T> AsyncTaskHandle<T> runDownload(String, IoSupplier<T>, Consumer<T>, Consumer<String>)` | public | `ContentDownloadViewModel.java:143,186,218`；`InstanceContentViewModel.java:174` | 42 调用（见 2.1） | 无 | 无；由 supplier 自行捕获/创建令牌 | 无页面作用域；调用方持有句柄 | `AsyncTaskHandle<T>` | `TaskLane.DOWNLOAD` 走旧通道；失败 `FailureMode.REPORT`；关闭后提交返回 cancelled | 保留公共适配 | `LegacyDownloadChannelTest`、`ManagedDownloadExecutionTest`、`DownloadLifecycleAcceptanceTest`、A01-T4 |
| `<T> AsyncTaskHandle<T> run(TaskLane, String, IoSupplier<T>, Consumer<T>, Consumer<String>)` | public | `FrontendServices.java:191`（`runDownload`）；其他 `run*` 方法内部调用 | 0 测试直接调用 `run(TaskLane` | 无 | 无 | 无页面作用域 | `AsyncTaskHandle<T>` | `DOWNLOAD` 特判到 `submitLegacyDownload`（`:408-411`）；`DIRECTORY_SCAN` 使用独立线程池 | 保留公共适配 | `DirectoryScanSchedulingTest`、`LegacyDownloadChannelTest` |
| `<T> Submission submitDownloadTask(String, DownloadTask.Control, IoSupplier<T>, Consumer<T>, Consumer<String>)` | public | 0 生产调用 | 43 调用（`ManagedDownloadExecutionTest` 36、`LegacyDownloadChannelTest` 3、`DownloadLifecycleAcceptanceTest` 4） | 无 | 调用方提供的 `DownloadTask.Control` | 无页面作用域 | `Submission` | 关闭时 `ALREADY_CANCELLED`；执行器拒绝时 `REJECTED`/`FAILED`；运行时错误清理后重抛 | 保留公共适配 | `ManagedDownloadExecutionTest`、`DownloadLifecycleAcceptanceTest`、A01-T2 |
| `<T> DownloadTask startManagedDownload(DownloadTask.Managed, String, IoSupplier<T>, Consumer<T>, Consumer<String>, Consumer<DownloadTask>, Consumer<DownloadTask>)` | public | `DownloadTaskRunner.java:98` | 8 调用（`ManagedDownloadExecutionTest`）+ 3 测试覆盖 + 1 `super` 调用；另 9 处 `runner.startManaged` 间接进入 | 无 | `ManagedDownload` 绑定 `Control`；工作体使用 `executionToken()` | 无页面作用域；任务可跨页面存活 | `DownloadTask` | 登记回调抛错时失败清理并重抛；关闭后取消；终态单次交付 | 正式迁移 | `ManagedDownloadRunnerTest`、`DownloadTaskIntegrationTest`、`DownloadTaskRaceTest`、A01-T1/T2 |
| `void shutdownManagedDownloads()` | public | 0 生产调用；仅测试 | 7 行（见 2.3） | 无 | 对活动受管任务调用 `control.requestCancel()` | 仅关闭受管提交；不影响旧通道和执行器 | void | 见 4.1；终态保留，FX 回调抑制 | 保留公共适配（受管关闭契约） | `ManagedDownloadExecutionTest`、`LegacyDownloadChannelTest`、`ManagedDownloadRunnerTest` |
| `void shutdown()` | public | `MainViewModel.java:259` | 各测试 teardown 及 `ManagedDownloadExecutionTest`/`LegacyDownloadChannelTest` 等 | 无 | 取消受管和旧任务 | 全量关闭：管理/旧提交门禁和下载执行器均关闭；不取消页面以外的外部资源 | void | 见 4.2；不等待 `downloadExecutor` 终止，只等待设置线程最多 5 秒 | 正式迁移（启动器退出路径） | `ManagedDownloadExecutionTest`、`LegacyDownloadChannelTest`、`DownloadLifecycleAcceptanceTest` |
| `void shutdownDownloadChannel()` | private | `FrontendServices.java:649` | 通过 `shutdown()` 间接测试 | 无 | 取消受管/旧任务 | 见 4.2 | void | 锁内关闭两个标志；`finally` 关闭执行器 | 正式迁移（内部实现） | `ManagedDownloadExecutionTest`、`LegacyDownloadChannelTest` |
| `boolean tryStartManagedDownload(ManagedDownload<?>)` / `void removeActiveManagedDownload(ManagedDownload<?>)` / `boolean isManagedDownloadsShutdown()` | package-private | `ManagedDownload.java:228,365-369`；`FrontendServices.java:292,306` | 由 `ManagedDownloadExecutionTest` 等间接覆盖 | 无 | 无 | 无 | boolean/void | 锁内检查活动集合和关闭标志；`tryStartControl()` 是 `QUEUED -> RUNNING` 的唯一门禁 | 正式迁移（内部实现） | `ManagedDownloadExecutionTest`、`DownloadTaskRaceTest` |
| `int activeManagedDownloadCount()` | public | 0 生产调用；仅测试 | 53 行（见 2.3） | 无 | 无 | 无 | int | 返回当前受管活动集合大小，不是累计总数，不含旧任务 | 保留公共适配（观测值） | `ManagedDownloadExecutionTest`、`ManagedDownloadRunnerTest`、`DownloadLifecycleAcceptanceTest` |
| `private void submitLegacyDownload(...)` / `private boolean tryStartLegacyDownload(LegacyDownloadRun)` / `private void unregisterLegacyDownload(LegacyDownloadRun)` | private | `FrontendServices.java:409,434,468,478`；`LegacyDownloadRun.run` `:756` | `LegacyDownloadChannelTest` 通过 `runDownload`、反射 `legacyDownloadRuns` 和 `newTaskFor` 夹具间接测试 | 无 | 由调用方/业务体自行管理 | 无页面作用域 | `AsyncTaskHandle`/boolean/void | 物理提交点在 `:434`；门禁在 `:468-476`；关闭和异常时撤销登记 | 保留公共适配（内部实现；随 `runDownload` 保留） | `LegacyDownloadChannelTest`、`ManagedDownloadExecutionTest` |
| `private static final class LegacyDownloadRun implements Runnable`（`run`、`tryStart`、`denyStart`、`cancelFromGate`、`attachFuture`、`cancelFromShutdown`、`cancelBeforeStart`） | private | `FrontendServices.java:424,738-826` | `LegacyDownloadChannelTest` 通过 `PausingCancelExecutor`/`SubmitPausingExecutor` 间接控制时序 | 无 | 完成时取消 `CompletableFuture`；Future 由 `attachFuture` 绑定 | 无页面作用域 | void | 未绑定 Future 时可被 shutdown 先取消，绑定后补发 `Future.cancel(true)`；`cancelFromGate` 拒绝启动 | 保留公共适配（内部实现） | `LegacyDownloadChannelTest`、`ManagedDownloadExecutionTest` |

### 5.3 `DownloadTaskRunner`、`DownloadTask`、`ManagedDownload`、`DownloadTelemetry`、`AsyncTaskHandle`

| 完整签名 | 可见性 | 调用方及行号 | 测试/反射 | 读取的设置 | 令牌来源 | 页面关闭效果 | 返回值 | 异常/取消语义 | 处置 | 验收用例 |
|---|---|---|---|---|---|---|---|---|---|---|
| `<T> DownloadTask start(Spec, Start<T>, Consumer<T>, Consumer<String>, Consumer<DownloadTask>)` | package-private | 0 生产调用 | `DownloadTaskRunnerTest` 10 个用例的 10 次调用；无反射 | 无 | `new DownloadCancellationToken()`（`:50`） | 无页面作用域 | `DownloadTask` | 返回 `AsyncTaskHandle.cancelled()` 时转 `CANCELLED`；启动异常先 `task.fail` 再重抛；成功/失败直写 `complete/fail` | 内部方法可删（A05 及以后；本步保留） | `DownloadTaskRunnerTest`（10 个用例） |
| `<T> DownloadTask startManaged(FrontendServices, Spec, String, Work<T>, Consumer<T>, Consumer<String>, Consumer<DownloadTask>)` | package-private | `ContentDownloadViewModel.java:301`、`VersionInstallViewModel.java:178` | 9 次直接调用（`ManagedDownloadRunnerTest` 8、`DownloadTaskIntegrationTest:924`）+ 间接覆盖 | 无 | `managed.control().executionToken()`（`:97`） | 无页面作用域；页面销毁不取消真实受管任务 | `DownloadTask` | 经 `FrontendServices.startManagedDownload` 登记；`Work` 抛出的异常由 `ManagedDownload` 分类为 `CANCELLED`/`FAILED`/`SUCCEEDED` | 正式迁移 | `ManagedDownloadRunnerTest`、`DownloadTaskIntegrationTest`、`DownloadTaskRaceTest` |
| `DownloadTaskRunner.Start<T>.start(DownloadTelemetry, DownloadCancellationToken, Consumer<T>, Consumer<String>)` | package-private（嵌套接口） | 仅 `DownloadTaskRunner.start` 的测试 lambda（10 处） | 通过 `DownloadTaskRunnerTest` 的 lambda 使用；无反射 | 无 | 调用方传入的 `telemetry`/`token` | 无 | `AsyncTaskHandle<?>` | 旧回调式执行适配；无生产实现 | 内部方法可删（与 `start` 一并评估） | `DownloadTaskRunnerTest` |
| `DownloadTaskRunner.Work<T>.run(DownloadListener, DownloadCancellationToken)` | package-private（嵌套接口） | `ContentDownloadViewModel.java:295-300`、`VersionInstallViewModel.java:175-177` | 生产 lambda 2 处；测试 lambda 多处（`ManagedDownloadRunnerTest`、`DownloadTaskIntegrationTest`） | 无 | 受管 `executionToken()` | 无页面取消 | `T` 或 `IOException`/`InterruptedException` | 工作体异常由 `ManagedDownload` 统一分类，不直接在 worker 写 UI | 正式迁移 | `ManagedDownloadRunnerTest`、`DownloadTaskIntegrationTest` |
| `DownloadTask(String, Object[], String, DownloadTelemetry, DownloadCancellationToken)` | public | `DownloadTaskRunner.java:51` | `DownloadTaskTest` 9、`ModDetailDownloadLifecycleTest:1625`、`TasksViewTest:374`、`TasksViewModelTest:41` | 无 | 传入的 `DownloadCancellationToken` | 无页面作用域 | `DownloadTask` | 非受管；`token()` 返回可写令牌；`attach`/`complete`/`fail`/`markCancelled` 直写允许 | 保留公共适配 | `DownloadTaskTest`、`DownloadTaskLifecycleTest`、`DownloadTaskRaceTest` |
| `DownloadTask.createManaged(String, Object[], String)` | public | `DownloadTaskRunner.java:94` | `ManagedDownloadRunnerTest`、`DownloadTaskIntegrationTest` 等使用；无反射 | 无 | 内部 `new DownloadCancellationToken()` | 无页面作用域 | `DownloadTask.Managed` | 创建 `QUEUED` 任务、`DownloadTelemetry(lifecycle, false)` 和 `Control`；直写被禁用 | 正式迁移 | `ManagedDownloadRunnerTest`、`DownloadTaskTest`、`DownloadTaskRaceTest` |
| `void attach(BooleanSupplier)` | public | `DownloadTaskRunner.java:76` | `DownloadTaskTest`/`DownloadTaskLifecycleTest` 覆盖；无反射 | 无 | 非受管任务的取消动作 | 无 | void | 受管任务抛 `UnsupportedOperationException`（`:115-118`）；终态后不绑定 | 保留公共适配 | `DownloadTaskTest` |
| `boolean cancel()` | public | `DownloadProgressView.java:98`（用户点击取消当前 `DownloadTask`）；生产无其他直接调用；测试通过 `task::cancel` 调用，见 `DownloadTaskRaceTest:515`、`DownloadTaskIntegrationTest` | 测试覆盖取消/重入竞态；无反射（反射的是 `DownloadTask.listeners`） | 无 | 受管委托 `Control.cancel()`；非受管用 `cancelAction` 或 `token.cancel()` | `ModDetailView.dispose` 只释放监听，不取消真实任务；任务页/进度页取消按钮调用本方法；`ManageInstancesView` 的 `ViewScope.track` 取消的是 `AsyncTaskHandle.cancel()`，不是本方法 | boolean | `QUEUED` 直接取消；`RUNNING` 进入 `CANCELLING`；终态返回 false | 正式迁移/保留公共 API | `DownloadTaskTest`、`DownloadTaskRaceTest`、`ManagedDownloadExecutionTest`、`ModDetailDownloadLifecycleTest` |
| `void markCancelled()` / `void complete()` / `void fail(String)` | public | `DownloadTaskRunner.java:68,78,103`；视图/测试直接调用 | `DownloadTaskTest`、`DownloadTaskLifecycleTest`、`TasksViewModelTest` 等；无反射 | 无 | 非受管任务令牌/直写 | 无页面取消 | void | 受管任务由 `ensureDirectTerminalWriteAllowed` 拒绝（`:194-199`）；终态不可重复写入 | 保留公共适配 | `DownloadTaskTest`、`DownloadTaskLifecycleTest` |
| `void dispatchTerminalOnce()` | package-private | `DownloadTask` 直写方法（`:154,161,168`）；`ManagedDownload.deliver`（`ManagedDownload.java:390`）通过 `Control` 调用 | `DownloadTaskTest`、`DownloadTaskLifecycleTest`；`getDeclaredField("listeners")` 观察监听器数量 | 无 | 无 | 无 | void（实际 boolean） | 生命周期锁内保证一次派发、清空取消动作（`:180-192`） | 正式迁移（内部实现） | `DownloadTaskTest`、`ModDetailDownloadLifecycleTest` |
| `ManagedDownload(FrontendServices, String, DownloadTask.Control, IoSupplier<T>, Consumer<T>, Consumer<String>)` | package-private | `FrontendServices.java:238-241` | 经 `ManagedDownloadExecutionTest` 覆盖 | 无 | `Control` | 无页面作用域 | 实例 | 构造时绑定 `Control.bindCancelAction`（`:240`） | 正式迁移 | `ManagedDownloadExecutionTest`、`DownloadTaskRaceTest` |
| `void ManagedDownload.finishTerminal(TerminalKind, T, String)` / `void deliver(TerminalKind, T, String)` | private | `ManagedDownload.java:259,271,293,305,329,340,358,365-397` | `ManagedDownloadExecutionTest` 的 FX 交付/关闭/错误回调用例 | 无 | 无 | `deliver` 检查 `isManagedDownloadsShutdown()`（`:387-389`） | void | 先移出活动集合，再按 FX 规则派发监听器和业务回调；监听器异常与业务异常合并（`:435-453`） | 正式迁移（内部实现） | `ManagedDownloadExecutionTest`、`ManagedDownloadRunnerTest` |
| `public DownloadTelemetry()` | public | `DownloadTaskRunner.java:49`（独立旧 `start`） | 34 处无参构造；`DownloadTelemetryTest`、`DownloadTaskTest`、`DownloadTaskLifecycleTest` 等 | 无 | 无（监听器/遥测状态） | 无页面作用域 | 实例 | 创建 `RUNNING` 生命周期且允许直写终态；独立遥测构造器保留 | 保留公共适配 | `DownloadTelemetryTest`、`DownloadTaskTest`、`DownloadTaskLifecycleTest` |
| `DownloadTelemetry(DownloadTaskLifecycle)` | package-private | 0 生产调用 | `DownloadTaskLifecycleTest` 17 处构造调用（其中 4 处跨行写法，均为单参）；`DownloadTaskTest` 间接使用 | 无 | 无 | 无 | 实例 | 以传入生命周期初始化，默认允许直写终态（供测试/独立遥测使用） | 正式迁移（内部构造） | `DownloadTaskLifecycleTest`、`DownloadTaskTest`、`DownloadTaskRaceTest` |
| `DownloadTelemetry(DownloadTaskLifecycle, boolean)` | package-private | `DownloadTask.java:48`（受管任务传 `false`） | 0 处测试直接构造；受管任务测试间接覆盖 | 无 | 无 | 无 | 实例 | `false` 禁止直写终态；受管任务必须经 `Control` | 正式迁移（内部构造） | `DownloadTaskLifecycleTest`、`DownloadTaskRaceTest` |
| `AsyncTaskHandle(CompletableFuture<T>, Future<?>)` / `static <T> AsyncTaskHandle<T> cancelled()` | public / public static | main 3 处 `new`（`FrontendServices.java:531`、`GameDirectoryViewModel.java:214`、`AsyncTaskHandle.java:30`）；`cancelled()` main 8 处（`FrontendServices` 7、`GameDirectoryViewModel:113`） | 16 处 `new`、12 处 `cancelled()` 测试使用；无反射 | 无 | 无 | 调用方通过 `cancel()` 取消；页面作用域由 `ViewScope.track` 负责 | 实例/取消句柄 | `cancel()` 取消 completion 并中断 running；`isCancelled`/`isDone` 供页面判断 | 保留公共适配 | `AsyncTaskHandleTest`、`LegacyDownloadChannelTest`、`ManagedDownloadExecutionTest`、`DirectoryScanSchedulingTest` |

### 5.4 后端 `BackendDownloads` 与 `BackendInstances` 重载

后端方法都是同步阻塞 API，调用线程由执行器提供；它们不读前端页面作用域，也不自行切换 UI。表中“调用方”只统计仓库源码中的可见调用，不把 `CAMLFront` 的同名方法算作后端调用。

#### 5.4.1 下载、整合包和实例安装重载

| 完整签名 | 可见性 | 调用方及行号 | 测试/反射 | 读取的设置 | 令牌来源 | 页面关闭效果 | 返回值 | 异常/取消语义 | 处置 | 验收用例 |
|---|---|---|---|---|---|---|---|---|---|---|
| `ModDownloadResult downloadMod(ModFile, Path, String, VersionIsolationMode, DownloadListener)` | public | 0 仓库调用 | 0 | 无（内部捕获快照） | `new DownloadCancellationToken()`（`:281-282`） | 无页面作用域 | `ModDownloadResult` | 同步 `IOException`/`InterruptedException`；经 6 参重载捕获快照 | 保留公共适配 | 后端下载测试/基线编译 |
| `ModDownloadResult downloadMod(ModFile, Path, String, VersionIsolationMode, DownloadListener, DownloadCancellationToken)` | public | 0 仓库调用 | 0 | 无（`captureTaskSnapshot()` `:290-291`） | 调用方令牌 | 无 | `ModDownloadResult` | 同上；快照在调用线程捕获 | 保留公共适配 | 后端下载测试 |
| `ModDownloadResult downloadMod(ModFile, Path, String, VersionIsolationMode, DownloadTaskSnapshot, DownloadListener, DownloadCancellationToken)` | public | `ContentDownloadViewModel.java:144-152` | 经前端集成测试间接覆盖 | 不读可变设置；使用显式 snapshot | 调用方令牌 | 无 | `ModDownloadResult` | `Objects.requireNonNull(snapshot)`（`:300`）；委托 `modService.download` | 保留公共适配（显式重载） | `DownloadPolicyIsolationTest`、`DownloadTaskIntegrationTest` |
| `ModDownloadResult downloadContent(ModContentType, ModFile, Path, String, VersionIsolationMode, DownloadListener)` | public | 0 仓库调用 | 0 | 无（内部捕获快照） | `new DownloadCancellationToken()`（`:307-308`） | 无 | `ModDownloadResult` | 同步异常；委托 7 参重载 | 保留公共适配 | 后端下载测试 |
| `ModDownloadResult downloadContent(ModContentType, ModFile, Path, String, VersionIsolationMode, DownloadListener, DownloadCancellationToken)` | public | 0 仓库调用 | `DownloadPolicyIsolationTest.java:328,339`（2 处） | 无（`:316-317` 捕获快照） | 调用方令牌 | 无 | `ModDownloadResult` | 同上 | 保留公共适配 | `DownloadPolicyIsolationTest` |
| `ModDownloadResult downloadContent(ModContentType, ModFile, Path, String, VersionIsolationMode, DownloadTaskSnapshot, DownloadListener, DownloadCancellationToken)` | public | `ContentDownloadViewModel.java:235-236` | `DownloadPolicyIsolationTest.java:314`（1 处）；前端经集成测试间接覆盖 | 显式 snapshot | 调用方令牌 | 无 | `ModDownloadResult` | 校验 snapshot；委托 `modService.download` | 保留公共适配（显式重载） | `DownloadPolicyIsolationTest`、`DownloadTaskIntegrationTest` |
| `ModDownloadResult installModpack(ModFile, Path, String, DownloadListener, DownloadCancellationToken)` | public | 0 仓库调用 | 0 | 无（`:333` 捕获快照） | 调用方令牌 | 无 | `ModDownloadResult` | 同步异常；委托显式快照重载 | 保留公共适配 | 整合包后端测试/基线编译 |
| `ModDownloadResult installModpack(ModFile, Path, String, DownloadTaskSnapshot, DownloadListener, DownloadCancellationToken)` | public | `ContentDownloadViewModel.java:246-247` | 经 `InstanceInstallRefreshTest`/`QueuedDownloadSnapshotTest` 间接覆盖 | 显式 snapshot | 调用方令牌 | 无 | `ModDownloadResult` | 校验 snapshot；委托 `modpackInstaller.install` | 保留公共适配（显式重载） | `QueuedDownloadSnapshotTest`、`InstanceInstallRefreshTest` |
| `InstalledVersion installInstance(InstallRequest, DownloadListener, DownloadCancellationToken)` | public | 0 仓库生产调用 | `InstallInstanceApiTest.java:31,37`（2 处） | `resolveInstallIsolationMode`（`:377-383`）：Forge+OptiFine 读 `SettingsService.versionIsolationMode()`，其余 `FULL` | 调用方令牌 | 无 | `InstalledVersion` | `Objects.requireNonNull(request)`；内部捕获快照（`:357`）后调用 5 参重载 | 保留公共适配 | `InstallInstanceApiTest` |
| `InstalledVersion installInstance(InstallRequest, VersionIsolationMode, DownloadListener, DownloadCancellationToken)` | public | 0 仓库直接调用 | 0 | 无（`captureTaskSnapshot()` `:365`） | 调用方令牌 | 无 | `InstalledVersion` | 捕获快照后委托显式重载 | 保留公共适配 | 后端安装测试 |
| `InstalledVersion installInstance(InstallRequest, VersionIsolationMode, DownloadTaskSnapshot, DownloadListener, DownloadCancellationToken)` | public | `VersionInstallViewModel` 经 `FrontendServices.downloads().installInstance` 调用（`VersionInstallViewModel.java:176-177`）；`BackendDownloads.installLegacy` 调用（`:395-396`） | 4 处直接调用：`DownloadPolicyIsolationTest.java:90,105,196,218`；另经 `DownloadTaskIntegrationTest`、`QueuedDownloadSnapshotTest` 间接覆盖 | 显式 snapshot，不读可变设置 | 调用方令牌 | 无 | `InstalledVersion` | 校验参数（`:372-374`）；委托 `dispatcher.installNew` | 正式迁移（后端显式快照入口） | `DownloadPolicyIsolationTest`、`DownloadTaskIntegrationTest`、`QueuedDownloadSnapshotTest` |

#### 5.4.2 `BackendDownloads` 的 13 个旧安装重载（全部保留）

这些重载均经私有 `installLegacy`（`BackendDownloads.java:385-397`）构造 `InstallRequest`、捕获 `DownloadTaskSnapshot`（`:394`）、解析隔离模式并进入 `installInstance`；公开签名和 String 实例名语义不得删除。

| 完整签名 | 可见性 | 调用方及行号 | 测试/反射 | 读取的设置 | 令牌来源 | 页面关闭效果 | 返回值 | 异常/取消语义 | 处置 | 验收用例 |
|---|---|---|---|---|---|---|---|---|---|---|
| `InstalledVersion installVersion(String versionId, Path gameDirectory, DownloadListener listener)` | public | 0 仓库直接调用 | 0 直接引用 | 经 `installLegacy` 捕获快照；Forge+OptiFine 才读隔离，Vanilla 为 `FULL` | `:402` 委托 4 参重载，最终在 5 参处新建令牌 | 无页面作用域 | `InstalledVersion` | 同步异常；`installLegacy` 校验实例名 | 保留公共适配（13 之一） | 后端安装/兼容回归 |
| `InstalledVersion installVersion(String versionId, String instanceId, Path gameDirectory, DownloadListener listener)` | public | 0 生产调用 | `GameDirectoryInspectionTest.java:62`、`InstallInstanceApiTest.java:29` | 同上 | 4 参重载转 5 参，新建令牌（`:408-409`） | 无 | `InstalledVersion` | 同上 | 保留公共适配（13 之一） | `GameDirectoryInspectionTest`、`InstallInstanceApiTest` |
| `InstalledVersion installVersion(String versionId, String instanceId, Path gameDirectory, DownloadListener listener, DownloadCancellationToken token)` | public | 0 仓库调用 | 0 直接引用（由 4 参重载进入） | 同上；`installLegacy` 在 `:394` 捕获快照 | 调用方令牌 | 无 | `InstalledVersion` | 同 `installLegacy`；取消令牌传至 `installInstance` | 保留公共适配（13 之一） | 后端安装/兼容回归 |
| `InstalledVersion installFabricVersion(String gameVersion, String instanceId, String loaderVersion, FabricApiVersion apiVersion, Path gameDirectory, DownloadListener listener)` | public | 0 生产调用 | `RealClientSmokeMain.java:179`（测试源码中的 smoke 工具，不是 JUnit 断言） | 同上（Fabric 走 `FULL`） | `new DownloadCancellationToken()`（`:449-450`） | 无 | `InstalledVersion` | 同上 | 保留公共适配（13 之一） | 冒烟工具调用/后端安装兼容回归 |
| `InstalledVersion installFabricVersion(String gameVersion, String instanceId, String loaderVersion, FabricApiVersion apiVersion, Path gameDirectory, DownloadListener listener, DownloadCancellationToken token)` | public | 0 仓库调用 | 0 | 同上 | 调用方令牌 | 无 | `InstalledVersion` | `installLegacy`；Fabric spec | 保留公共适配（13 之一） | 后端安装/兼容回归 |
| `InstalledVersion installForgeVersion(String gameVersion, String instanceId, ForgeVersion version, Path gameDirectory, DownloadListener listener)` | public | 0 生产调用 | `RealClientSmokeMain.java:202`（smoke 工具） | 同上 | `new DownloadCancellationToken()`（`:491-492`） | 无 | `InstalledVersion` | 同上 | 保留公共适配（13 之一） | 冒烟工具调用/后端安装兼容回归 |
| `InstalledVersion installForgeVersion(String gameVersion, String instanceId, ForgeVersion version, Path gameDirectory, DownloadListener listener, DownloadCancellationToken token)` | public | 0 仓库调用 | 0 | 同上 | 调用方令牌 | 无 | `InstalledVersion` | `installLegacy`；Forge spec | 保留公共适配（13 之一） | 后端安装/兼容回归 |
| `InstalledVersion installNeoForgeVersion(String gameVersion, String instanceId, NeoForgeVersion version, Path gameDirectory, DownloadListener listener)` | public | 0 生产调用 | `RealClientSmokeMain.java:215`（smoke 工具） | 同上 | `new DownloadCancellationToken()`（`:508-509`） | 无 | `InstalledVersion` | 同上 | 保留公共适配（13 之一） | 冒烟工具调用/后端安装兼容回归 |
| `InstalledVersion installNeoForgeVersion(String gameVersion, String instanceId, NeoForgeVersion version, Path gameDirectory, DownloadListener listener, DownloadCancellationToken token)` | public | 0 仓库调用 | 0 | 同上 | 调用方令牌 | 无 | `InstalledVersion` | `installLegacy`；NeoForge spec | 保留公共适配（13 之一） | 后端安装/兼容回归 |
| `InstalledVersion installQuiltVersion(String gameVersion, String instanceId, String loaderVersion, QuiltApiVersion apiVersion, Path gameDirectory, DownloadListener listener)` | public | 0 生产调用 | `RealClientSmokeMain.java:190`（smoke 工具） | 同上 | `new DownloadCancellationToken()`（`:561-562`） | 无 | `InstalledVersion` | 同上 | 保留公共适配（13 之一） | 冒烟工具调用/后端安装兼容回归 |
| `InstalledVersion installQuiltVersion(String gameVersion, String instanceId, String loaderVersion, QuiltApiVersion apiVersion, Path gameDirectory, DownloadListener listener, DownloadCancellationToken token)` | public | 0 仓库调用 | 0 | 同上 | 调用方令牌 | 无 | `InstalledVersion` | `installLegacy`；Quilt spec | 保留公共适配（13 之一） | 后端安装/兼容回归 |
| `InstalledVersion installForgeOptiFineVersion(String gameVersion, String instanceId, ForgeVersion forgeVersion, OptiFineVersion optiFineVersion, Path gameDirectory, DownloadListener listener)` | public | 0 生产调用 | `RealClientSmokeMain.java:244`（smoke 工具） | 同上；Forge+OptiFine 会在 `resolveInstallIsolationMode` 读取当前隔离设置（`:377-383`） | `new DownloadCancellationToken()`（`:579-580`） | 无 | `InstalledVersion` | 同上 | 保留公共适配（13 之一） | 冒烟工具调用/后端安装兼容回归 |
| `InstalledVersion installForgeOptiFineVersion(String gameVersion, String instanceId, ForgeVersion forgeVersion, OptiFineVersion optiFineVersion, Path gameDirectory, DownloadListener listener, DownloadCancellationToken token)` | public | 0 仓库调用 | 0 | 同上 | 调用方令牌 | 无 | `InstalledVersion` | `installLegacy`；Forge+OptiFine spec | 保留公共适配（13 之一） | 后端安装/兼容回归 |

#### 5.4.3 实例内容更新入口

| 完整签名 | 可见性 | 调用方及行号 | 测试/反射 | 读取的设置 | 令牌来源 | 页面关闭效果 | 返回值 | 异常/取消语义 | 处置 | 验收用例 |
|---|---|---|---|---|---|---|---|---|---|---|
| `ModDownloadResult updateInstanceMod(Path gameDirectory, String instanceId, String currentFileName, ModFile latestFile, DownloadListener listener)` | public | `InstanceContentViewModel.java:175-176` | `InstanceModUpdateTest.java:45,76,105` | 规范化目录、`InstanceNameRules.validate`（`:398`）；锁内 `configuredIsolation()`（`:405`）；`InstanceInspector.dataDirectory`（`:406-407`） | 方法内新建 `new DownloadCancellationToken()`（`:441`），不接收外部令牌 | 无页面作用域；前端 `ManageInstancesView` 另外用 `ViewScope` 取消句柄 | `ModDownloadResult` | `InstanceInstallLock` 内 staging/原子替换/回滚（`:443-454`）；中断仅依赖 Future 中断，令牌未被前端置位 | 保留公共适配（行为延后迁移/补令牌） | `InstanceModUpdateTest`；A01-T3 |

#### 5.4.4 必须保留的构造器、setter 与独立类型

| 类型/成员 | 可见性/位置 | 用途与保留理由 |
|---|---|---|
| `BackendDownloads(Path, SettingsService, VersionManifestService, ModService, ModpackInstaller, ModIconService, FabricService, ForgeService, NeoForgeService, QuiltService, OptiFineService, LoaderInstallDispatcher, InstallerApprovalService, DownloadPolicyStore)` | package-private；`BackendDownloads.java:83-115` | 运行 `CAMLBackend` 组装（`CAMLBackend.java:108-114`）；后端旧构造器不改为公开 API，也不删除 |
| `BackendDownloads.setInstallerApproval(InstallerApproval)` | public；`:117-119` | 运行/测试/审批路径使用；保留 setter |
| `BackendDownloads.setDownloadConcurrency(int)` | public；`:165-172` | 设置持久化并同步 policy；保留兼容 setter |
| `BackendDownloads.setArchiveExtractionLimits(int, long, long)` | public；`:186-195` | 历史配置入口，测试和设置服务使用；保留 |
| `BackendDownloads.setDownloadSource(DownloadSourceMode, String)` | public；`:205-220` | 自定义/镜像来源设置；保留 |
| `BackendInstances(SettingsService, MetadataService, ModService)` | package-private；`BackendInstances.java:42-46` | `CAMLBackend` 组装；保留后端旧构造器 |
| `CAMLBackend(BackendConfig)` | public；`CAMLBackend.java:82` | 公开后端 facade 构造器；保留 |
| `DownloadTask(String, Object[], String, DownloadTelemetry, DownloadCancellationToken)` 及非受管 `attach`/`complete`/`fail`/`markCancelled` | public；`DownloadTask.java:28,113,150,158,165` | 独立任务兼容能力，`DownloadTaskRunner.start` 与测试使用；`ContentInstallTarget`/受管控制不改变其契约 |
| `DownloadTelemetry()` | public；`DownloadTelemetry.java:43-45` | 独立遥测构造器；生产 `DownloadTaskRunner.start:49` 和 34 处测试使用 |
| `AsyncTaskHandle(CompletableFuture<T>, Future<?>)` / `AsyncTaskHandle.cancelled()` / `cancel()` / `isCancelled()` / `isDone()` | public；`AsyncTaskHandle.java:19,27,38,47,51` | 通用异步句柄；旧通道、目录扫描、版本 Java 检查等共享；不得因旧下载迁移删除 |

## 6. 当前已存在且本步不改动的契约

- **内容安装目标**：`ContentInstallTarget`（`ContentInstallTarget.java:11-25`）要求 `gameDirectory` 非空并规范化为绝对路径，`instanceId` 经 trim 后非空白（`isBlank`），`isolationMode` 非空；它是不可变 record，不持有 `LaunchSettings`、JavaFX 属性，也不在 FX 线程探测文件系统。`ContentDetailViewModel.currentInstallTarget`（`:102-124`）在页面点击时冻结：整合包强制 `FULL` 并 trim 实例名，普通内容按当前 `selectedInstanceId` 和 `fullVersionIsolation` 生成目标。
- **策略快照**：`DownloadTaskSnapshot` 与安装目标职责分离。受管内容安装的捕获点是 `ContentDownloadViewModel.startContentInstallWork`：`ContentDownloadViewModel.java:294`；正式版本安装的捕获点是 `DownloadsView.java:403,439`（最终确认时）与兼容 `VersionInstallViewModel.java:161`；旧内容兼容重载分别在 `ContentDownloadViewModel.java:125,167,204` 捕获；后端对应显式重载在 `BackendDownloads.java:226` 捕获默认策略。`DownloadTaskSnapshot` 不重新读取 `SettingsService`。
- **状态转换**：`DownloadTaskState`（`DownloadTaskState.java:6-29`）定义 `QUEUED/RUNNING/CANCELLING/SUCCEEDED/FAILED/CANCELLED`，`isActive()` 包含前三态，`canCancel()` 只包含 `QUEUED/RUNNING`；`DownloadTaskTransitions`（`:10-26`）是唯一允许转换表，终态不能再次写入。受管任务只能经 `DownloadTask.Control` 写入（`DownloadTask.java:194-199`），非受管任务直写保留兼容。
- **执行器与线程**：`FrontendServices.newDownloadExecutor`（`:97-103`）创建名为 `caml-download-worker` 的单线程守护执行器；受管 `ManagedDownload.futureTask` 与旧 `LegacyDownloadRun` 都提交到它（`:264`、`:434`）。`directoryScanExecutor`（`:34-38`）只承载 `TaskLane.DIRECTORY_SCAN`；`DownloadTaskRunner` 与 `ManagedDownload` 不创建线程。`ArchitectureBoundaryTest.java:256-271` 禁止 task/download viewmodel 包依赖执行器类型。
- **架构测试实际范围**：`ArchitectureBoundaryTest.java:155-197` 约束状态规则不依赖 UI/服务/persistence 及 `DownloadPolicyStore`，View 不得写任务状态/遥测；`:240-254` 禁止 ViewModel 直接依赖 `DownloadPolicyStore`/`SettingsService`；`:200-237` 提供反向夹具。`DownloadTaskPresentation` 的无状态性和 `ContentInstallTarget` 不可变性尚无专门 ArchUnit 规则完整固化，本步只记录事实，不修改测试或文档。
- **页面作用域**：`ModDetailView` 在构造时通过 `scope.listen` 监听目标相关属性（`ModDetailView.java:139` 等），`dispose()` 关闭 scope、移除任务监听器、清空 `activeButtonTasks`/`buttonFiles`/`activeContentOperations`/`taskOperations`（`:638-651`），不取消真实任务；`ManageInstancesView` 的旧 `updateMod` 通过 `scope.track` 取消 `AsyncTaskHandle`（`:294`），回调用 `!scope.isClosed()` 防护（`:297,302`）。
- **后端目录语义**：`GameDataLayout.resolve`（`:47-55`）中 `FULL -> versions/<id>`、`NONE -> .minecraft` 根目录；`effectiveIsolation`（`:21-28`）检测到 `.caml-modpack.json` 时强制 `FULL`；`InstanceLayout.gameDataDirectory`（`:48-50`）和 `InstanceInspector.dataDirectory`（`:58-62`）只做路径解析，文件系统探测由后端在合适线程完成。`BackendInstances.updateInstanceMod` 在锁内重新读取设置，见 3.1。

## 7. 四列处置汇总

### 正式迁移

- 版本安装：`DownloadsView.submitConfirmedInstall` -> `DownloadsViewModel.startVersionInstallNow(request, snapshot, ...)` -> `VersionInstallViewModel.startVersionInstallNow(request, snapshot, ...)` -> `DownloadTaskRunner.startManaged` -> `FrontendServices.startManagedDownload` -> `ManagedDownload` -> `downloadExecutor` -> `BackendDownloads.installInstance(request, isolation, snapshot, ...)`。
- 内容详情安装：`ModDetailView.startDownload` 捕获 `ContentInstallTarget` -> `ContentDetailViewModel.installAtTarget` -> `DownloadsViewModel.startContentInstallAtTarget` -> `ContentDownloadViewModel.startContentInstallAtTarget` -> `startContentInstallWork`（捕获 `DownloadTaskSnapshot`）-> `DownloadTaskRunner.startManaged` -> `FrontendServices.startManagedDownload` -> `ManagedDownload` -> `downloadExecutor` -> `BackendDownloads.downloadContent`/`installModpack`。
- 受管执行基础设施：`DownloadTaskRunner.startManaged`/`Work`、`ManagedDownload`、`FrontendServices.submitDownloadTask`/`startManagedDownload`/`tryStartManagedDownload`/`removeActiveManagedDownload`、`DownloadTask.createManaged`/`Control`/`dispatchTerminalOnce`、`TaskLane.DOWNLOAD` 共享线程、`DownloadTaskPresentation`（当前展示投影，不在本次修改范围）。

### 保留公共适配

- `BackendDownloads` 的 13 个旧安装重载（`installVersion`×3、`installFabricVersion`×2、`installForgeVersion`×2、`installNeoForgeVersion`×2、`installQuiltVersion`×2、`installForgeOptiFineVersion`×2），以及 `downloadMod`×3、`downloadContent`×3、`installModpack`×2、`installInstance`×3。
- `BackendDownloads` 旧构造器和 `setInstallerApproval`/`setDownloadConcurrency`/`setArchiveExtractionLimits`/`setDownloadSource` setter；`BackendInstances` 旧构造器和 `updateInstanceMod` 公共签名；`CAMLBackend(BackendConfig)`。
- 前端旧入口：`DownloadsViewModel.downloadMod`/`downloadContent`/`installModpack`、`startContentInstall`（String 实例名）、`startVersionInstallNow` 无快照重载、`startVersionInstall`；`ContentDetailViewModel.install`；`ContentDownloadViewModel` 对应包内方法。
- `FrontendServices.runDownload`/`run(TaskLane...)`/`submitLegacyDownload`/`LegacyDownloadRun`（旧通道）；`FrontendServices.submitDownloadTask` 与 `shutdownManagedDownloads()`（公共测试/兼容入口）；`activeManagedDownloadCount()` 观测值。
- 独立任务能力：`DownloadTask` 公开构造器、`attach`、`cancel`、`complete`、`fail`、`markCancelled` 及非受管令牌；`DownloadTelemetry()` 独立构造器；通用 `AsyncTaskHandle` 构造器、`cancelled()`、`cancel()`、`isCancelled()`、`isDone()`。

### 内部方法可删

- `DownloadTaskRunner.start(Spec, Start<T>, ...)` 与嵌套 `Start<T>`（生产调用 0，测试 `DownloadTaskRunnerTest` 10 次，无反射）；其私有辅助 `completeAndRun`/`failAndRun`/`runTerminalWrite`（`DownloadTaskRunner.java:102-133`）仅在旧 `start` 内使用。按照 A05 的前置条件，在后续步骤确认没有生产调用后再处理；本步不删除、不修改。
- 当前没有其他满足“包内可见、无生产调用、无公开 API 约定、无反射依赖”的下载入口方法。`LegacyDownloadRun` 虽为私有实现，但被公开 `runDownload` 兼容通道依赖，不能提前删除。

### 延后

- 管理实例页旧 Mod 更新迁入受管任务：`ManageInstancesView.updateMod` -> `HomeViewModel.updateInstanceMod` -> `InstanceContentViewModel.updateInstanceMod` -> `FrontendServices.runDownload` -> `BackendInstances.updateInstanceMod`。当前缺少 `DownloadTaskSnapshot`、缺少调用方取消令牌（后端在 `BackendInstances.java:441` 新建），且 `InstanceInstallRefreshTest` 故意用旧 `downloadMod` 阻塞单线程队列（`:128,278,410`）来验证刷新/排队。
- 移除旧 `runDownload`/`LegacyDownloadRun` 通道本身、清理 `DownloadsViewModel` 三个无生产调用的公共旧方法：保留至兼容调用和测试夹具迁移完成。
- 全局下载去重、调度器、跨页面任务归属和 P0-4.3 范围：本步不引入，不改变线程数或队列策略。

## 8. A01 验收对照

| 编号 | 结果 | 证据 |
|---|---|---|
| T1：基线直接 `runDownload` 调用数 | 通过：`InstanceContentViewModel` 1 处（`:174`），`ContentDownloadViewModel` 3 处（`:143,186,218`），合计 4 处生产调用 | 2.1、2.2 统计；全仓库 `runDownload` 测试 42 调用均为测试代码，不与生产计数混淆 |
| T2：`FrontendServices` 两个物理提交点及活动数含义 | 通过：受管 `execute` 在 `:264`（`activeManagedDownloads` 登记后）；旧 `submit` 在 `:434`（`legacyDownloadRuns` 登记后）；`activeManagedDownloadCount()` 只返回当前活动受管数（`:309-313`），不是累计总数、不含旧任务；受管任务总数只在 `DownloadTaskList.tasks()` | 3.4、5.2、5.3 |
| T3：管理页关闭、NONE/FULL 目录、旧任务中断 | 通过：`ManageInstancesView` 关闭通过 `scope.close()`/`ViewScope.track` 取消 `AsyncTaskHandle`，回调检查 `!scope.isClosed()`（`:297,302`）；`FULL -> versions/<id>`、`NONE -> .minecraft`、整合包强制 `FULL`（`GameDataLayout.java:21-28,47-55`、`InstanceInspector.java:58-62`）；旧任务中断依赖 Future 中断，后端新建令牌（`BackendInstances.java:441`）是已知兼容缺口 | 3.1、3.4、6；`InstanceInstallRefreshTest`、`InstanceModUpdateTest` |
| T4：文档外零改动与后续可复查清单 | 通过：仅新增 `design/download-compatibility-audit.md`；没有修改源码、测试、资源或其他设计文档；本文件第 5、6、7 节构成后续可复查的兼容接口清单 | `git status --short` 只显示本文件；`git diff --check` 通过；未填写未发生的迁移结果 |

## 9. 基线验证记录

### 9.1 命令与模块状态

```bash
git diff --check
git status --short
./gradlew --configure-on-demand :CAMLBackend:test --rerun --tests '*InstanceModUpdateTest'
./gradlew --configure-on-demand :CAMLFront:test --rerun --tests '*DownloadTaskRunnerTest' --tests '*ManagedDownloadRunnerTest' --tests '*LegacyDownloadChannelTest' --tests '*DownloadLifecycleAcceptanceTest' --tests '*ArchitectureBoundaryTest'
./gradlew test --continue
./gradlew test --continue --rerun
git diff --check
git diff --stat
git status --short
```

- JDK 25 / Gradle Wrapper 9.8.2；定向命令使用 `--rerun`，测试任务全部实际执行，无失败。
- `./gradlew test --continue` 执行了 `:CAMLBackend:test` 与 `:CAMLFront:test`；`:CAMLLanguage:test`、`:CAMLUI:test` 为 `UP-TO-DATE`，因此**不把这两个任务计入本次实际通过**。随后执行 `./gradlew test --continue --rerun`，四个模块的测试任务均为实际执行。
- 全量 `--rerun` 结果为各模块 `tests / failures / errors / skipped`：`CAMLBackend` 825/0/0/0（157 个 suite），`CAMLFront` 545/0/0/0（72 个 suite），`CAMLLanguage` 4/0/0/0（2 个 suite），`CAMLUI` 1/0/0/0（1 个 suite）。定向与全量分别计数，未把两组计数相加作为单一实际执行数。

### 9.2 定向测试明细（实际执行）

| 模块与命令 | 测试类 | tests | failures | errors | skipped | XML |
|---|---|---:|---:|---:|---:|---|
| `:CAMLBackend:test --rerun --tests '*InstanceModUpdateTest'` | `InstanceModUpdateTest` | 3 | 0 | 0 | 0 | `CAMLBackend/build/test-results/test/TEST-org.chs.camlauncher.backend.api.InstanceModUpdateTest.xml` |
| `:CAMLFront:test --rerun --tests '*DownloadTaskRunnerTest' ...` | `ArchitectureBoundaryTest` | 13 | 0 | 0 | 0 | `CAMLFront/build/test-results/test/TEST-org.chs.camlauncher.front.ArchitectureBoundaryTest.xml` |
| 同上 | `LegacyDownloadChannelTest` | 13 | 0 | 0 | 0 | `CAMLFront/build/test-results/test/TEST-org.chs.camlauncher.front.model.LegacyDownloadChannelTest.xml` |
| 同上 | `DownloadLifecycleAcceptanceTest` | 2 | 0 | 0 | 0 | `CAMLFront/build/test-results/test/TEST-org.chs.camlauncher.front.viewmodel.download.DownloadLifecycleAcceptanceTest.xml` |
| 同上 | `DownloadTaskRunnerTest` | 10 | 0 | 0 | 0 | `CAMLFront/build/test-results/test/TEST-org.chs.camlauncher.front.viewmodel.download.DownloadTaskRunnerTest.xml` |
| 同上 | `ManagedDownloadRunnerTest` | 8 | 0 | 0 | 0 | `CAMLFront/build/test-results/test/TEST-org.chs.camlauncher.front.viewmodel.download.ManagedDownloadRunnerTest.xml` |

定向前端合计：5 个 suite、46 个 tests、0 failures / 0 errors / 0 skipped。随后全量 `--rerun` 会覆盖同一 `build/test-results/test` 路径的 XML；当前这些文件反映全量运行，但每个类别的 tests 数与定向运行一致（见上表类名）。

### 9.3 全量测试明细（实际执行）

| 模块 | tests | failures | errors | skipped | XML 目录 |
|---|---:|---:|---:|---:|---|
| `CAMLBackend` | 825 | 0 | 0 | 0 | `CAMLBackend/build/test-results/test/` |
| `CAMLFront` | 545 | 0 | 0 | 0 | `CAMLFront/build/test-results/test/` |
| `CAMLLanguage` | 4 | 0 | 0 | 0 | `CAMLLanguage/build/test-results/test/` |
| `CAMLUI` | 1 | 0 | 0 | 0 | `CAMLUI/build/test-results/test/` |

### 9.4 未执行项、平台限制与剩余风险

- 未在 Windows 或 macOS 运行；本报告只记录 Linux x86_64（Arch Linux）上的 JDK 25 / JavaFX 25.0.3 结果。
- 未使用真实网络游戏目录或外部 Minecraft 数据；所有验证均为仓库测试及其临时目录/回环夹具。
- `shutdownManagedDownloads()` 目前无生产调用，只有测试覆盖；后续若改变其公共语义，需要同步更新 `LegacyDownloadChannelTest`、`ManagedDownloadExecutionTest` 和 `ManagedDownloadRunnerTest`。
- `BackendInstances.updateInstanceMod` 在锁内读取可变隔离设置且不转发外部取消令牌；`InstanceInstallRefreshTest` 依赖旧 `downloadMod` 阻塞共享队列，后续迁移时必须用等价并发夹具替换而不能降低断言。
- `LegacyDownloadChannelTest` 反射 `legacyDownloadRuns` 并重写 `newTaskFor`；`DownloadTaskIntegrationTest`/`ModDetailDownloadLifecycleTest` 反射视图方法和监听器字段；重构内部结构时应保留测试可观察契约或先提供等价验证入口。
- 文档与架构检查限制：仓库没有 `module-info.java`，公开可见性由 Java 修饰符和模块依赖决定；`ArchitectureBoundaryTest` 目前没有专门检查 `DownloadTaskPresentation` 无状态性和 `ContentInstallTarget` 不可变性的细粒度规则，不能把本清单中的代码事实表述为已由 ArchUnit 固化。

本步结束，等待审核后进入下一任务书。

## 10. A03 与 R6b 落地后的兼容入口复核

> 复核日期：2026-12-29；复核基线：`7a2db310cae424cbe2b6ad467e9921f856c7e02b`（PR #391）。
> 复核依据是当前 `CAMLBackend/src/main` 与 `CAMLFront/src/main` 的实际调用链；A01 第 1–9 节的历史记录
> 保持不变。当前正式管理页的 Mod 更新已经走受管六态任务，旧入口仅作为兼容 API 与测试路径保留。

| 类与方法 | A01 时状态 | 当前状态 | 当前正式调用方 | 返回类型 | 取消令牌来源 | 是否登记受管任务 | 后续归属 |
|---|---|---|---|---|---|---|---|
| `DownloadsViewModel.downloadMod` | 保留公共适配（旧下载通道） | 保留；未迁入受管六态 | 无正式页面调用；仅公共兼容 API/测试 | `AsyncTaskHandle<ModDownloadResult>` | 调用方传入 `DownloadCancellationToken`；入口捕获 `DownloadTaskSnapshot` 后走 `runDownload` | 否 | CAMLdebt A04 |
| `DownloadsViewModel.downloadContent` | 保留公共适配（旧下载通道） | 保留；未迁入受管六态 | 无正式页面调用；仅公共兼容 API/测试 | `AsyncTaskHandle<ModDownloadResult>` | 调用方传入 `DownloadCancellationToken`；入口捕获 `DownloadTaskSnapshot` 后走 `runDownload` | 否 | CAMLdebt A04 |
| `DownloadsViewModel.installModpack` | 保留公共适配（旧下载通道） | 保留；未迁入受管六态 | 无正式页面调用；仅公共兼容 API/测试 | `AsyncTaskHandle<ModDownloadResult>` | 调用方传入 `DownloadCancellationToken`；入口捕获 `DownloadTaskSnapshot` 后走 `runDownload` | 否 | CAMLdebt A04 |
| `ContentDownloadViewModel` 对应旧入口（`downloadMod`、`downloadContent`、`installModpack`） | 保留公共适配（包内旧方法） | 保留三个 `context.runDownload` 调用点 | 仅由 `DownloadsViewModel` 三个公开旧入口转发 | `AsyncTaskHandle<ModDownloadResult>` | 调用方令牌；入口捕获 `DownloadTaskSnapshot` | 否 | CAMLdebt A04 |
| `HomeViewModel.updateInstanceMod` | 管理页旧链（延后迁移） | 保留兼容转发；正式管理页已改用 `startModUpdate` | 无正式页面调用；公共兼容 API | `AsyncTaskHandle<ModDownloadResult>` | 调用方无令牌参数；后端旧重载在锁内新建 `DownloadCancellationToken` | 否 | CAMLdebt A04 |
| `InstanceContentViewModel.updateInstanceMod` | 管理页旧链（延后迁移） | 保留；调用 `BackendInstances.updateInstanceMod` 旧重载 | `HomeViewModel.updateInstanceMod`（兼容转发） | `AsyncTaskHandle<ModDownloadResult>` | 调用方无令牌参数；后端旧重载新建令牌 | 否 | CAMLdebt A04 |
| `HomeViewModel.startModUpdate` | 未实现（当时管理页仍走旧链） | 正式管理页入口；转发至 `DownloadsViewModel` | `ManageInstancesView` | `DownloadTask` | `DownloadTask.createManaged` 创建，`ManagedDownload` 传递 | 是 | R6b 正式链路 |
| `DownloadsViewModel.startModUpdate` | 未实现 | 转发至 `ContentDownloadViewModel.startModUpdate` | `HomeViewModel.startModUpdate` | `DownloadTask` | 受管任务令牌 | 是 | R6b 正式链路 |
| `ContentDownloadViewModel.startModUpdate` | 未实现 | 构造受管 Mod 更新任务，以 `ModUpdateKey` 去重 | `DownloadsViewModel.startModUpdate` | `DownloadTask` | `DownloadTask.createManaged` 创建并由 `ManagedDownload` 传递 | 是 | R6b 正式链路；R7 扩展物理互斥 |
| `BackendInstances.updateInstanceMod` 旧重载 | 保留公共适配（旧签名） | 保留；在实例锁内读取 `configuredModIsolation()` 并新建令牌 | `InstanceContentViewModel.updateInstanceMod`（旧兼容链） | `ModDownloadResult` | 调用方不传入令牌；后端新建 `DownloadCancellationToken` | 否（后端执行入口） | 保留公共签名；A04 评估 |
| `BackendInstances.updateInstanceMod` 显式重载 | 未列为正式管理页入口 | 正式更新重载；使用显式隔离模式与调用方令牌 | `ContentDownloadViewModel.startModUpdate` | `ModDownloadResult` | 调用方传入 `DownloadCancellationToken` | 否（由前端受管任务登记） | R6b 正式链路 |
| `DownloadTaskRunner.start` | 内部方法可删（生产调用 0，测试调用 10） | 相同；生产调用 0，仅测试调用 10 | 无 | `DownloadTask` | 方法内创建 `DownloadCancellationToken`，通过 `AsyncTaskHandle` 取消 | 否 | CAMLdebt A05 |
| `DownloadTaskRunner.startManaged` | 正式迁移基础设施 | 正式受管任务构造入口 | `ContentDownloadViewModel.startContentInstallWork`、`ContentDownloadViewModel.startModUpdate`、`VersionInstallViewModel` | `DownloadTask` | `DownloadTask.createManaged` / `Control.executionToken()` | 是 | R6b 正式链路 |

当前生产 `runDownload` 调用点仍为 4 处：`ContentDownloadViewModel` 3 处（`downloadMod`、`downloadContent`、
`installModpack` 的旧入口）及 `InstanceContentViewModel.updateInstanceMod` 1 处；`FrontendServices.runDownload`
是声明和转发入口，不另计为业务调用。`DownloadsViewModel` 三个公开旧方法没有正式页面调用；正式管理页
通过 `startModUpdate` 进入受管任务。`startManaged` 有 3 处生产调用，`DownloadTaskRunner.start` 生产调用为 0。
上述旧入口在当前阶段均未删除，不能把正式页面写成仍在调用旧入口。

## 11. R7-C 完成后的兼容入口复核（2026-12-31）

> 复核基线：`e4b8b5bb89ea41b9c64a2083db52082b484a9066`（PR #403）；扫描范围为
> `CAMLFront/src/main`、`CAMLFront/src/test`、`CAMLBackend/src/main` 与 `CAMLBackend/src/test`。
> 本节只记录扫描结果与边界，不实施 A04/A05 迁移。

| 入口 | 公开性 | 当前生产调用次数与调用方 | 当前测试调用次数 | 是否走受管任务/返回类型 | 取消令牌与策略捕获 | 后续归属 |
|---|---|---|---|---|---|---|
| `DownloadsViewModel.downloadMod` | public | 仅自身转发至 `ContentDownloadViewModel`；无正式页面调用 | 3 次（`InstanceInstallRefreshTest`） | 否；返回 `AsyncTaskHandle<ModDownloadResult>`，走 `runDownload` | 调用方传入 `DownloadCancellationToken`；入口捕获 `DownloadTaskSnapshot` | A04 |
| `DownloadsViewModel.downloadContent` | public | 仅自身转发；无正式页面调用 | 0 次 | 否；`AsyncTaskHandle`，走 `runDownload` | 调用方令牌；入口捕获快照 | A04 |
| `DownloadsViewModel.installModpack` | public | 仅自身转发；无正式页面调用 | 0 次 | 否；`AsyncTaskHandle`，走 `runDownload` | 调用方令牌；入口捕获快照 | A04 |
| `ContentDownloadViewModel` 三个对应旧入口 | 包内 | 3 处 `context.runDownload` 调用点，仅由上述三个公开方法转发 | 通过上述调用间接覆盖 | 否；`AsyncTaskHandle` | 调用方令牌；入口捕获快照 | A04 |
| `HomeViewModel.updateInstanceMod` | public | 仅转发至 `InstanceContentViewModel`；无生产调用方 | 0 次 | 否；`AsyncTaskHandle` | 无令牌参数；后端旧重载在锁内新建令牌 | A04 |
| `InstanceContentViewModel.updateInstanceMod` | 包内 | 由 `HomeViewModel.updateInstanceMod` 兼容转发调用 1 处 | 间接 0 次直接调用 | 否；`AsyncTaskHandle`，走 `runDownload` | 无令牌参数；调用 `BackendInstances.updateInstanceMod` 旧重载 | A04 |
| `DownloadTaskRunner.start` | 包内 | 0 次 | 10 次（`DownloadTaskRunnerTest`） | 否；返回 `DownloadTask` 但仅经旧 `AsyncTaskHandle` 通道，不登记 `DownloadTask.createManaged` 受管状态机 | 方法内创建 `DownloadCancellationToken`，并绑定 `AsyncTaskHandle` 取消 | A05 |
| `DownloadTaskRunner.Start<T>` | 包内嵌套接口 | 0 次独立实现；仅 `DownloadTaskRunner.start` 形参引用 | 10 个测试 lambda（`DownloadTaskRunnerTest`） | 否；旧 `start` 适配回调 | 由 `DownloadTaskRunner.start` 传入 `DownloadCancellationToken` | A05 |
| `DownloadTaskRunner.startManaged` | 包内 | 3 次：`VersionInstallViewModel` 1、`ContentDownloadViewModel.startContentInstallWork` 1、`ContentDownloadViewModel.startModUpdate` 1 | 9 次（`DownloadTaskIntegrationTest` 1、`ManagedDownloadRunnerTest` 8） | 是；创建并登记受管 `DownloadTask.Managed` | `DownloadTask.createManaged` 创建令牌，`ManagedDownload` 传递 | R6b 正式链路 |

- 当前生产 `runDownload` 业务调用点仍为 4 处：`ContentDownloadViewModel` 的 `downloadMod`/`downloadContent`/
  `installModpack` 各 1 处，以及 `InstanceContentViewModel.updateInstanceMod` 1 处；`FrontendServices.runDownload`
  自身声明不计为业务调用。
- R7 的 `ModDirectoryLock` 只补齐后端四条正式写入链路的共享 Mod 目录互斥，不改变上述入口的调度语义、公共
  签名或下载策略捕获位置。旧入口与正式受管任务仍共用单线程 `downloadExecutor`；单线程队列不能代替后端
  目录锁，后端目录锁也不会使它们并行。
- 建议后续 A04 先迁移 `DownloadsViewModel.downloadMod`/`downloadContent`/`installModpack` 与
  `HomeViewModel.updateInstanceMod`/`InstanceContentViewModel.updateInstanceMod` 到受管任务和显式
  `ContentInstallTarget`；确认无调用后再由 A05 删除 `DownloadTaskRunner.start` 和 `DownloadTaskRunner.Start`。
  截至本阶段，这些兼容 API 均未删除。

## 12. A04 完成后的兼容入口（2026-12-31）

> A04 实际起点：`abc2c5e39dcfbd7487490166e8f8fe53e8b104fb`（PR #405，分支 `namelessgod2008`）。
> 本节只记录 A04 兼容入口等价收拢后的结果；A01 第 1–9 节与第 11 节历史审计保留。A04 不迁移受管任务，
> 不修改执行器、取消协议或后端事务，底层物理提交通道的统一留待 A06。

### 公共签名与可见性

| 方法 | 可见性 | 返回类型 | 是否登记可见 `DownloadTask` | 令牌来源 | 下载策略快照 |
|---|---|---|---|---|---|
| `DownloadsViewModel.downloadMod(ModFile, Path, String, boolean, DownloadListener, DownloadCancellationToken, Consumer<ModDownloadResult>, Consumer<String>)` | public | `AsyncTaskHandle<ModDownloadResult>` | 否 | 调用方 `DownloadCancellationToken`；`AsyncTaskHandle.cancel()` 另行取消句柄/中断工作体 | 在提交时由 `ContentDownloadViewModel.downloadContent` 顶层入口捕获一次 |
| `DownloadsViewModel.downloadContent(ModContentType, ModFile, Path, String, boolean, DownloadListener, DownloadCancellationToken, Consumer<ModDownloadResult>, Consumer<String>)` | public | `AsyncTaskHandle<ModDownloadResult>` | 否 | 调用方令牌；句柄取消不回写调用方令牌 | 在提交时由 `ContentDownloadViewModel.downloadContent` 顶层入口捕获一次 |
| `DownloadsViewModel.installModpack(ModFile, Path, String, DownloadListener, DownloadCancellationToken, Consumer<ModDownloadResult>, Consumer<String>)` | public | `AsyncTaskHandle<ModDownloadResult>` | 否 | 调用方令牌；句柄取消不回写调用方令牌 | 在提交时由 `ContentDownloadViewModel.installModpack` 捕获一次 |
| `HomeViewModel.updateInstanceMod(Path, String, String, ModFile, DownloadListener, Consumer<ModDownloadResult>, Consumer<String>)` | public | `AsyncTaskHandle<ModDownloadResult>` | 否 | 无调用方令牌；`BackendInstances.updateInstanceMod` 旧重载在实例锁内创建令牌 | 不捕获 `DownloadTaskSnapshot`；后端旧重载在实例锁内读取 `configuredModIsolation()` |
| `ContentDetailViewModel.install(ModFile, String, Consumer<ModDownloadResult>, Consumer<String>)` | public | `DownloadTask` | 是（String 实例名形式的受管兼容入口） | `DownloadTask.createManaged` 创建令牌 | 在 `DownloadsViewModel.startContentInstall` -> `ContentDownloadViewModel.startContentInstallWork` 提交受管任务时捕获 |
| `ContentDetailViewModel.installAtTarget(ModFile, ContentInstallTarget, Consumer<ModDownloadResult>, Consumer<String>)` | public | `DownloadTask` | 是（正式页面入口） | 受管任务控制令牌 | 同上，但使用显式 `ContentInstallTarget` |

### 实际调用链与后端等价性

- `DownloadsViewModel.downloadMod → ContentDownloadViewModel.downloadMod
  → ContentDownloadViewModel.downloadContent(ModContentType.MOD) → context.runDownload
  → downloadContentNow → BackendDownloads.downloadContent → ModService.download`。
  原额外接收 `DownloadTaskSnapshot` 的私有 `downloadMod` 重载已删除；
  `ContentDownloadViewModel.downloadContent` 顶层入口统一捕获一次快照后进入 `context.runDownload`。
- `BackendDownloads.downloadMod(..., snapshot, listener, token)` 与
  `BackendDownloads.downloadContent(ModContentType.MOD, ..., snapshot, listener, token)` 的显式快照重载
  均调用 `ModService.download(file, ModContentType.MOD, gameDirectory, instanceId, isolationMode,
  snapshot, listener, token)`；参数顺序、快照、监听器、令牌、结果类型、目标目录和异常传播一致。
- `DownloadsViewModel.installModpack` 仍按通知实例 -> 调用方成功回调的顺序执行，成功包装器未增加
  自动选择、受管登记或额外页面刷新。
- `HomeViewModel.updateInstanceMod` 继续转发至 `InstanceContentViewModel.updateInstanceMod`，保持
  `AsyncTaskHandle` 返回值、旧后端重载和不登记可见任务的行为；正式管理页仍使用 `startModUpdate`。
- 正式页面调用点保持：`ModDetailView` 使用 `ContentDetailViewModel.installAtTarget`，
  `ManageInstancesView` 使用 `HomeViewModel.startModUpdate`，无正式页面降级到旧兼容 API。

### `runDownload` 业务调用点收敛

A04 后生产 `runDownload` 业务调用点由 4 处收敛为 3 处：

1. `ContentDownloadViewModel.downloadContent`（同时服务 `downloadMod` 与 `downloadContent`）。
2. `ContentDownloadViewModel.installModpack`。
3. `InstanceContentViewModel.updateInstanceMod`。

`FrontendServices.runDownload` 的方法声明不计入业务调用。旧任务与正式受管任务仍共用单线程
`downloadExecutor`；A04 未修改执行器实现、取消协议或线程池。

### 测试覆盖

- 新增 `LegacyContentApiTest` 覆盖 T01–T15：旧 `downloadMod`、`downloadContent(MOD)` 的真实本地 HTTP
  下载、NONE/FULL 落点、调用方 token 预取消、排队/运行中 handle 取消、错误 SHA-1、null 回调、
  显式安装目标冻结、整合包通知顺序与次数；T07 通过最大累计下载字节数验证调用方 token 取消后不会再处理
  第二段响应；T12 验证两个旧 MOD 入口在排队和设置切换后均完成真实 HTTP 与文件写入；T12b 使用两个普通
  条目的 WORLD ZIP 验证解压限制快照冻结。
- T16 复用 `DownloadTaskIntegrationTest#legacyStringInstallEntryKeepsNoDirectoryErrorAndAsyncInstanceValidation`
  覆盖 ASCII 空格、制表符、U+3000、U+2003 与绑定设置下 `gameDirectory=null`；
  `LegacyContentApiTest#t16StringCompatibilityNullAndNoDirectoryContract` 补充 `instanceId=null` 的异步失败
  与未绑定设置的同步 `mods.detail.noGameDirectory` 契约。T17 复用 `InstanceInstallRefreshTest` 及现有受管
  下载测试，确认旧/新任务继续共用单线程执行器。

### A04-R1 回归证据补强

- **MOD 排队契约**：T12 用 `ExecutorBlocker` 占用单线程下载通道，阻塞期间提交 `downloadMod`；修改设置并
  释放阻塞；等待首个任务完成后，再提交 `downloadContent(MOD)`。首个句柄未完成且 HTTP 为 0，释放后两次请求
  各执行一次、两个文件内容正确且无可见 `DownloadTask`。该用例只证明旧 MOD 入口的排队与完成契约，不将直接
  URL 下载成功解释为并发度策略冻结。
- **WORLD 解压限制快照冻结**：T12b 在排队前设置解压限制 `maxEntries=2`，提交含 `level.dat`、`extra.dat`
  两个普通条目的 WORLD ZIP 后、释放阻塞前改为 `maxEntries=1`。首个任务仍按提交时快照成功安装到
  `game/saves/one`；随后提交的同内容 ZIP 以 `mod.error.worldArchiveInvalid` 失败，`saves` 仅保留 `one`
  且无解压暂存残留，证明 WORLD 分支实际使用排队前捕获的 `DownloadTaskSnapshot` 解压限制。
- **下载最大进度取消验证**：T07 使用 8 KiB 首段与 8 KiB 第二段的受控 HTTP，首段产生有效进度后仅取消调用方
  `DownloadCancellationToken`，不调用 `AsyncTaskHandle.cancel()`。加强断言要求最大累计下载字节数
  `> 0 && <= 8192`，确保下载层在取消后不继续处理第二段，而不是只依据最终文件缺失推断令牌透传。

### A04 边界与后续职责

- A04 只保留兼容调用契约并收拢等价委托，不把旧入口改为受管任务，也不改变后端事务、R7 目录锁、
  `DownloadTaskRunner.start`/`Start` 或两类关闭语义。
- A05 负责清理确认无生产调用的 `DownloadTaskRunner.start` 与 `DownloadTaskRunner.Start` 等内部旧适配；
  A06 才负责统一底层物理提交/下载通道。A04 的兼容入口与现有 `AsyncTaskHandle` 契约保留到 A06 实施前。

## 13. A05 旧 DownloadTaskRunner 移除与测试证据迁移（2026-12-31）

> A05 实际起点：`7725e14a815937a738a19b880102689c8f6e2041`（PR #407，分支 `namelessgod2008`）。
> 本节记录 A05 等价清理；A01 第 1–9 节、第 10–11 节及第 12 节历史内容保留。

### 调用方数量与删除范围

- 删除前：`DownloadTaskRunner.start` 生产调用 0 处，测试调用 10 处且全部位于 `DownloadTaskRunnerTest`；
  `DownloadTaskRunner.startManaged` 生产调用 3 处：`ContentDownloadViewModel` 2 处（内容安装与实例 Mod 更新）及
  `VersionInstallViewModel` 1 处（版本安装）。
- 删除后：`DownloadTaskRunner.start` 与 `DownloadTaskRunner.Start<T>` 不再存在；旧测试调用为 0；生产
  `startManaged` 调用点仍为 3 处；`AsyncTaskHandle`、旧 `runDownload`、`LegacyDownloadRun` 及 A04 的 3 个
  `runDownload` 业务调用点保持不变。
- 删除内容：`Start<T>`、旧 `start(Spec, Start<T>, ...)`、`completeAndRun`、`failAndRun`、
  `runTerminalWrite`、`runCallback`、`rethrowCombined`、`rethrow` 及仅旧实现使用的 `AsyncTaskHandle`、
  `DownloadTelemetry`、`ErrorText` 导入。
- 保留内容：`Spec`、`Work<T>`、`DownloadTaskList tasks`、构造器、`startManaged`、`DownloadTask.createManaged`、
  `Control.executionToken()`、`tasks::register` 与 `services.startManagedDownload` 调用；`startManaged` 方法体未变。

### 十个旧用例迁移映射

| 旧用例 | 新测试类与方法 | 迁移说明 |
|---|---|---|
| T01 `successCompletesTaskAndRunsCallbacksInOrder` | `DownloadTaskRunnerTest#successCompletesTaskAndRunsTerminalListenerBeforeSuccessCallback` | 用 `WorkerGate` 控制工作体；终态监听器先于成功业务回调，回调时状态为 SUCCEEDED |
| T02 `failureMarksTaskFailedAndForwardsMessage` | `DownloadTaskRunnerTest#failureMarksTaskFailedAndForwardsManagedMessage` | 受控工作体失败；使用真实 `ErrorText.translate` 消息；失败回调时状态为 FAILED |
| T03 `synchronousStartFailureMarksTaskFailedAndDoesNotStart` | `DownloadTaskRunnerTest#registrationFailureMarksTaskFailedAndDoesNotStart`；`ManagedDownloadExecutionTest#startManagedDownloadDistinguishesSyncSubmissionFailureFromExecutorRejection` | 注册失败保留原异常并清理；普通同步提交异常重抛原对象；执行器拒绝保持独立 REJECTED 语义 |
| T04 `startedCallbackFailureLeavesRunningTaskRegistered` | `DownloadTaskRunnerTest#startedCallbackFailureLeavesAcceptedTaskRunning` | 提交已受理；`onStarted` 抛出保留原异常，任务保持 RUNNING 并最终正常成功 |
| T05 `alreadyCancelledHandleMarksTaskCancelledWithoutStartedCallback` | `DownloadTaskRunnerTest#registrationCancellationAndShutdownMapToManagedCancellation` | 映射为登记监听器提交前取消与服务关闭后提交；均为 CANCELLED、无工作体/onStarted/业务回调 |
| T06 `terminalListenerFailureDoesNotSuppressSuccessCallback` | `DownloadTaskRunnerTest#terminalListenerFailureDoesNotSuppressSuccessCallback`；`ManagedDownloadRunnerTest#managedTerminalListenerFailureDoesNotSuppressSuccessCallback` | FX 异步异常捕获确认监听器异常 identity；后续监听器与成功回调仍执行 |
| T07 `terminalListenerFailureDoesNotSuppressErrorCallback` | `DownloadTaskRunnerTest#terminalListenerFailureDoesNotSuppressErrorCallback` | 工作体失败 + 监听器异常；保留受管失败消息，错误回调仍执行，监听器异常异步传播 |
| T08 `businessCallbackFailureDoesNotRewriteSuccessfulState` | `DownloadTaskRunnerTest#businessCallbackFailureDoesNotRewriteSuccessfulState`；`ManagedDownloadRunnerTest#managedSuccessCallbackFailureDoesNotRewriteSuccessfulState` | 成功回调抛异常后任务保持 SUCCEEDED；异步捕获必须收到原异常，不再接受条件式断言 |
| T09 `listenerAndBusinessFailuresPreserveBothExceptions` | `DownloadTaskRunnerTest#listenerAndBusinessFailuresPreserveBothExceptions` | 监听器 A 为主异常、业务 B 恰好一次 suppressed；追加同一异常对象不自我 suppressed 场景 |
| T10 `terminalListenerErrorStillRunsBusinessCallbackAndPropagates` | `DownloadTaskRunnerTest#terminalListenerErrorStillRunsBusinessCallbackAndPropagates` | AssertionError 监听器仍执行业务回调；追加监听器 RuntimeException + 业务 AssertionError 的 Error 优先/suppressed 场景 |

### 旧同步协议与受管异步协议差异

- 旧 `start` 可在调用线程同步执行业务回调，业务成功可能早于 `onStarted`；受管 `startManaged` 创建
  `DownloadTask.Managed`，经单线程 `downloadExecutor` 异步执行，提交被接受后才调用 `onStarted`，终态经 FX 线程
  交付，终态监听器先于成功/失败业务回调。
- 受管同步提交失败由 `FrontendServices.startManagedDownload` 清理并重抛原异常；执行器
  `RejectedExecutionException` 走独立拒绝分支，任务 FAILED、错误回调执行而不重抛。旧“已取消句柄”协议映射为
  登记监听器取消和关闭后提交两种真实受管场景。
- 受管终态监听器与业务回调异常在 FX 线程经默认异常处理器传播；`ManagedDownload.rethrowCombined` 保持
  Error 优先、RuntimeException/Error 组合 suppressed，以及同一异常对象不自我 suppressed 的规则。

### 异常捕获与兼容能力保留

- 迁移后的异常测试使用 `UncaughtCapture`：设置默认异常处理器、有界 `CountDownLatch.await`、断言异常对象
  identity、数量与 suppressed，并在 `close()`/`finally` 恢复原处理器；已删除
  `ManagedDownloadRunnerTest` 与 `ManagedDownloadExecutionTest` 的条件式 `if (uncaught != null)` 断言。
- 独立 `DownloadTask` 公共构造器、原始 token、`attach`、`complete`、`fail`、`markCancelled` 及受管拒绝规则继续
  由 `DownloadTaskTest` 覆盖（T11–T20）；A05 未修改 `DownloadTask`、`DownloadTelemetry` 或受管状态机。
- `AsyncTaskHandle` 与旧 `runDownload`/`LegacyDownloadRun` 继续服务公共兼容入口；A04 的 3 个生产
  `runDownload` 业务调用点不变。A06 尚未执行，底层物理提交/下载通道仍待后续统一。

### 反向变异结果

- M1：监听器异常阻断业务回调 → `DownloadTaskRunnerTest#terminalListenerFailureDoesNotSuppressSuccessCallback`
  与 `#terminalListenerFailureDoesNotSuppressErrorCallback` 失败。
- M2：吞掉业务回调异常 → `#businessCallbackFailureDoesNotRewriteSuccessfulState` 失败（异步异常等待未命中）。
- M3：移除 `rethrowCombined` 的 suppressed 合并 → `#listenerAndBusinessFailuresPreserveBothExceptions` 失败
  （期望 1 个 suppressed，实际 0）。
- M4：吞掉监听器 AssertionError 且仍执行业务回调 → `#terminalListenerErrorStillRunsBusinessCallbackAndPropagates`
  失败（异步异常等待未命中）。
- M5：恢复正确实现后，隔离副本 `DownloadTaskRunnerTest`、`ManagedDownloadRunnerTest`、
  `ManagedDownloadExecutionTest` 共 62 项全部通过；正式仓库未保留变异或插桩。

## 14. A06a 下载通道行为基线与双关闭契约（2026-12-31）

> A06a 实际起点：`2ad358bfce52a495dcf33949db3c99c9b94effc3`（PR #408，分支 `namelessgod2008`）。
> 本轮只新增黑盒测试与审计记录，生产代码零修改；A06b/A06c 尚未实施。A01 第 1–9 节、第 10–11 节、
> 第 12 节与第 13 节历史内容保留。

### 14.1 三入口契约表

| 契约项 | 受管下载（`submitDownloadTask` / `startManagedDownload`） | `runDownload` | `run(TaskLane.DOWNLOAD, ...)` |
|---|---|---|---|
| 任务创建 | `DownloadTask.createManaged` 创建受管任务，`ManagedDownload` 包装 `FutureTask` | `AsyncTaskHandle` + `CompletableFuture` + `LegacyDownloadRun` | 与 `runDownload` 相同，经 `run` 的 `DOWNLOAD` 分支进入 `submitLegacyDownload` |
| 活动登记 | `activeManagedDownloads`，`activeManagedDownloadCount()` 可读 | `legacyDownloadRuns`，完成/取消时注销 | 与 `runDownload` 共用 `legacyDownloadRuns` |
| 物理提交 | `downloadExecutor.execute(download.futureTask())` | `downloadExecutor.submit(run)` | 与 `runDownload` 相同 |
| 开始裁决 | `downloadChannelLock` 内检查 `managedDownloadsShutdown` 与活动登记，再 `control.tryStart()` | `LegacyDownloadRun.run` 经 `tryStartLegacyDownload` 在 `downloadChannelLock` 内检查 `downloadChannelShutdown` 与登记 | 与 `runDownload` 相同 |
| 取消入口 | `DownloadTask.cancel()` 经 `Control.cancel()` 领取并执行绑定的 `ManagedDownload.handleCancelResult`；直接调用 `Control.requestCancel()` 只返回 `CancelResult`，由调用方处理结果，不会自行执行绑定取消动作 | `AsyncTaskHandle.cancel()`，同时取消 `CompletableFuture` 并取消/中断 `Future` | 与 `runDownload` 相同 |
| 逻辑完成 | 状态先进入终态，随后 `finishTerminal` 移除活动登记并排队 FX 交付 | `AsyncTaskHandle` 的 `completion` 完成或被取消；取消时逻辑完成早于物理退出 | 与 `runDownload` 相同 |
| 真实工作退出 | 工作体返回/抛出并完成 `finally` 清理后退出；`ManagedDownload.finally` 仅在取消时清理中断标记 | 工作体返回/抛出后 `LegacyDownloadRun` 退出；清理可能晚于逻辑句柄完成 | 与 `runDownload` 相同 |
| 取消后正常返回 | 若未抛出取消类异常，最终 `SUCCEEDED`，保留取消请求历史，成功回调执行一次 | 句柄保持 `CANCELLED`，不交付迟到成功回调 | 与 `runDownload` 相同 |
| 取消后独立失败 | 非取消类独立异常最终 `FAILED`，错误回调执行一次（后端 `CancellationException` 除外） | 句柄保持 `CANCELLED`，不交付迟到失败回调 | 与 `runDownload` 相同 |
| 执行器拒绝 | 服务未关闭：`Submission.REJECTED`、任务 `FAILED`、错误回调执行；服务已关闭：`ALREADY_CANCELLED`/`CANCELLED` | 返回 `AsyncTaskHandle.cancelled()`，不抛普通业务失败 | 与 `runDownload` 相同 |
| 同步异常 | 注册后、提交前抛出 `RuntimeException`/`Error` 时保留原对象、任务 `FAILED`、`onStarted` 为 0 并重抛 | 注销登记、取消内部完成并重抛原对象 | 与 `runDownload` 相同 |
| FX 成功交付 | `ManagedDownload.deliver` 在 FX 线程交付；受管关闭检查先于交付 | `newTask` 经 `Platform.runLater` 交付；外层包装检查 `downloadChannelShutdown` | 与 `runDownload` 相同 |
| FX 失败交付 | 同受管成功交付，失败文案来自受管失败翻译 | 同旧成功交付，失败回调经 `REPORT` 模式交付 | 与 `runDownload` 相同 |
| 部分关闭（`shutdownManagedDownloads`） | 拒绝新提交并取消活动/排队受管任务；已排队 FX 交付被抑制 | 不受影响，仍可提交、排队、执行与交付回调 | 与 `runDownload` 相同 |
| 完整关闭（`shutdown`） | 拒绝新提交；取消活动/排队任务；已完成但未交付的 FX 回调被抑制 | 拒绝新提交；取消活动/排队任务；未开始的 FX 回调被抑制 | 与 `runDownload` 相同 |
| 重复取消 | 状态进入 `CANCELLING`/终态后再次 `cancel()` 返回 `false` | 当前 JDK 25 下再次 `handle.cancel()` 仍返回 `true`，但 `FutureTask.cancel(true)` 只产生一次有效中断 | 与 `runDownload` 相同 |
| 返回类型 | `submitDownloadTask` 返回 `Submission`；`startManagedDownload` 返回 `DownloadTask` | `AsyncTaskHandle<T>` | `AsyncTaskHandle<T>` |

### 14.2 两种关闭协议

| 时刻 | `shutdownManagedDownloads()` | `shutdown()` |
|---|---|---|
| 排队中 | 受管任务 `QUEUED -> CANCELLED`，工作体 0 次，活动登记清理；旧任务继续排队并仍可执行 | 受管任务 `CANCELLED`，旧任务逻辑句柄立即取消、工作体 0 次，后续队列不再启动 |
| 工作运行中 | 受管任务 `RUNNING -> CANCELLING`，取消执行令牌并 `FutureTask.cancel(true)` 中断一次；旧任务不受影响 | 受管任务进入 `CANCELLING` 并中断一次；旧任务 `completion.cancel(false)` 后逻辑句柄立即完成取消，物理工作线程被中断一次 |
| 工作清理中 | 受管任务保持 `CANCELLING`，再次关闭不产生第二次有效中断；旧任务清理不受影响 | 受管任务保持 `CANCELLING` 直到工作体退出，关闭不再产生第二次有效中断；旧任务句柄已完成取消，工作体清理完成后退出 |
| 已完成但 FX 未消费 | 受管 `deliver` 检测到受管关闭并抑制监听器与业务回调；旧任务回调仍正常交付 | 受管与旧任务未开始的 FX 交付都被抑制，已完成任务的终态与句柄状态不被改写 |
| 业务回调已经开始执行 | 已进入的受管/旧业务回调不追溯撤销 | 已进入的受管/旧业务回调不追溯撤销；后续未开始交付按关闭规则抑制 |

`shutdown()` 还会关闭 `downloadExecutor`（`shutdown()`，非等待工作体退出）和其他辅助执行器；它不把逻辑完成等同于物理工作退出。

### 14.3 真实取消实验

- 环境：Linux x86_64，Java `25.0.5.1`（Oracle GraalVM `25.6.5.1+4.1`），Gradle `9.8.2`。
- `runDownload` 与 `run(TaskLane.DOWNLOAD)` 的真实运行中取消（`DownloadChannelContractTest#t12LegacyRepeatedCancelReturnsRecordedValueAndInterruptsWorkerOnce`）：
  - 第一次 `AsyncTaskHandle.cancel()` 返回 `true`；
  - 清理阶段第二次 `AsyncTaskHandle.cancel()` 在当前 JDK 25 下仍返回 `true`；
  - 逻辑句柄在第一次取消后立即 `isDone() == true` 且 `isCancelled() == true`；
  - 物理有效中断次数为 `1`，清理阶段第二次有效中断为 `0`；
  - 工作体在 `cleanupGate` 释放后才退出，后继任务在物理退出后才进入且未被遗留中断污染。
- `AsyncTaskHandle.cancelled()`（`DownloadChannelContractTest#t13CancelledAsyncTaskHandleReportsDoneCancelledAndCurrentRepeatCancel`）：
  - 初始即 `isDone() == true`、`isCancelled() == true`；
  - 首次和再次 `cancel()` 均返回 `true`。
- `AsyncTaskHandle.cancel()` 现行 Javadoc 写明“任务已完成或已取消时返回 `false`”，但当前实现委托 `CompletableFuture.cancel(true)`，已完成取消的 `CompletableFuture` 再次 `cancel(true)` 仍返回 `true`。这是已记录的公共契约差异，本轮不修改实现或 Javadoc；物理中断仍由 `FutureTask` 的一次性取消裁决保证最多一次。

### 14.4 测试迁移风险

- 既有 `LegacyDownloadChannelTest` 仍保留 `PausingCancelExecutor.newTaskFor(...)` 与反射读取 `legacyDownloadRuns` 的夹具：当前旧入口使用 `downloadExecutor.submit(run)`，`newTaskFor` 可观测提交路径；若 A06c 改为 `execute`，该夹具可能失去观测能力，需要迁移到黑盒观测。
- 新增 `DownloadChannelContractTest` 不读取 `legacyDownloadRuns`、`activeManagedDownloads`、`downloadChannelLock` 或其他私有实现字段，也不依赖 `newTaskFor` 或具体包装类名，仅使用公开只读状态、句柄、`activeManagedDownloadCount()` 与事件屏障。
- `submit` 与 `execute` 的差异会在 Future 绑定窗口暴露（T42）：旧入口使用 `submit`，受管入口使用 `execute`；A06b/A06c 统一物理通道时必须保留 T41/T42 的提交-关闭竞争语义。
- 受管与旧任务在取消后的业务交付语义不同：旧任务取消后迟到正常返回/独立失败都保持取消且不交付业务回调（T10/T11）；受管任务取消后正常返回可进入 `SUCCEEDED`、独立失败可进入 `FAILED`（T17/T18）。A06b/A06c 不得把二者机械合并。
- FX 排队后的关闭检查分属两处：受管在 `ManagedDownload.deliver` 检查 `managedDownloadsShutdown`，旧任务在 `whileDownloadChannelOpen` 回调执行时检查 `downloadChannelShutdown`；统一通道时需保留“逻辑完成不等于物理退出”和“排队 FX 回调仍按关闭规则抑制”。
- 本轮黑盒测试与既有 `ManagedDownloadExecutionTest`、`LegacyDownloadChannelTest`、`DownloadLifecycleAcceptanceTest`、`DirectoryScanSchedulingTest`、`AsyncTaskHandleTest` 共同覆盖 T01–T44；详细验收编号映射见下表。

| 验收编号 | 测试方法与结果 |
|---|---|
| T01–T03 | `DownloadChannelContractTest#t01ManagedFirstKeepsMixedEntriesOnOneFifoQueue`、`#t02RunDownloadFirstKeepsMixedEntriesOnOneFifoQueue`、`#t03GenericDownloadLaneFirstKeepsMixedEntriesOnOneFifoQueue`：三入口共用单线程队列，顺序严格 A→B→C→D，工作体峰值 1 |
| T04 | 复用 `DirectoryScanSchedulingTest#directoryScanCompletesWhileDownloadQueueIsBlocked`：下载队列阻塞时目录扫描先完成，排队下载未启动 |
| T05 | `DownloadChannelContractTest#t05NextWorkBodyStartsOnlyAfterPreviousWorkBodyExitsCleanup`：两者旧入口事件顺序验证 A-exit 先于 B-enter |
| T06–T07 | `DownloadChannelContractTest#t06LegacyEntriesDeliverSuccessOnFxAndFinishHandle`、`#t07LegacyEntriesDeliverFailureOnFxWithoutMarkingCancelled`：两旧入口成功/失败均完成句柄且不标记取消 |
| T08 | `DownloadChannelContractTest#t08LegacyQueuedCancellationSkipsWorkAndDoesNotBlockQueue`：排队取消工作体 0、回调 0、哨兵正常 |
| T09 / T44 | `DownloadChannelContractTest#t09LegacyRunningCancellationBlocksSuccessorUntilCleanupExits`、`#t16ManagedRunningCancellationKeepsCancellingAndRegistrationUntilExit`；`ManagedDownloadExecutionTest#cancellationKeepsCancellingUntilSupplierExitsAndNextTaskIsClean` |
| T10–T11 | `DownloadChannelContractTest#t10LegacyCancelledWorkReturningNormallySuppressesCallbacks`、`#t11LegacyCancelledWorkThrowingIoFailureSuppressesCallbacks` |
| T12–T13 | `DownloadChannelContractTest#t12LegacyRepeatedCancelReturnsRecordedValueAndInterruptsWorkerOnce`、`#t13CancelledAsyncTaskHandleReportsDoneCancelledAndCurrentRepeatCancel` |
| T14 | `DownloadChannelContractTest#t14LegacyEntriesAcceptNullCallbacks` |
| T15 | `DownloadChannelContractTest#t15ManagedQueuedCancellationDoesNotRunWorkOrBlockSuccessor`；`ManagedDownloadRunnerTest#queuedCancellationNotifiesListenersWithoutBusinessCallbacks` |
| T16 | `DownloadChannelContractTest#t16ManagedRunningCancellationKeepsCancellingAndRegistrationUntilExit`；`ManagedDownloadExecutionTest#cancellationKeepsCancellingUntilSupplierExitsAndNextTaskIsClean` |
| T17–T18 | `ManagedDownloadExecutionTest#cancelledTaskThatReturnsNormallyStillSucceeds`、`#cancelledTaskWithIndependentIoFailureEndsFailed` |
| T19 | `DownloadChannelContractTest#t19ManagedBusinessCallbackFailureDoesNotBlockFollowingDownload`；`DownloadTaskRunnerTest#businessCallbackFailureDoesNotRewriteSuccessfulState`；`ManagedDownloadRunnerTest#managedSuccessCallbackFailureDoesNotRewriteSuccessfulState` |
| T20–T21 | `ManagedDownloadExecutionTest#shutdownCancelsRunningAndQueuedTasksWithoutWaitingForWorkerExit` |
| T22–T25 | `DownloadChannelContractTest#t22PartialShutdownKeepsQueuedLegacyEntriesRunning`、`#t23PartialShutdownKeepsLegacyEntriesAcceptingSuccessAndFailure`、`#t24PartialShutdownRejectsManagedSubmissions`、`#t25PartialShutdownSuppressesManagedFxDeliveryButKeepsLegacyCallbacks`（同时覆盖受管成功/失败与旧成功/失败四类任务的 FX 交付抑制） |
| T26 | `DownloadChannelContractTest#t26FullShutdownClosesAllThreeSubmissionEntrances` |
| T27–T28 | `DownloadChannelContractTest#t27AndT28FullShutdownCancelsQueuedManagedAndBothLegacyEntries` |
| T29 | `DownloadChannelContractTest#t29FullShutdownInterruptsRunningLegacyCleanupOnceForBothEntries`（清理屏障持有期间重复完整关闭，首次有效中断 1 次、清理阶段额外中断 0 次）；`ManagedDownloadExecutionTest#fullShutdownPreservesLegacyDownloadShutdownSemantics` |
| T30–T32 | `DownloadChannelContractTest#t30ToT32FullShutdownSuppressesPendingFxDeliveryAndKeepsTerminalState`（同时覆盖受管成功/失败与旧成功/失败四类任务）；`ManagedDownloadExecutionTest#shutdownBeforePendingFxDeliverySuppressesUiButKeepsTerminalState`（部分关闭对照） |
| T33 | `DownloadChannelContractTest#t33RepeatedShutdownIsIdempotentAcrossChannels`、`#t33bRepeatedShutdownDuringRunningManagedCleanupInterruptsOnce`（覆盖部分→部分、部分→完整、完整→完整三种重复关闭） |
| T34 | `ManagedDownloadExecutionTest#unexpectedExecutorRejectionFailsQueuedTask` |
| T35 | `DownloadChannelContractTest#t35UnexpectedExecutorRejectionReturnsCancelledLegacyHandles` |
| T36–T39 | `DownloadChannelContractTest#t36AndT37SynchronousSubmissionFailuresPreserveObjectAndAllowRecovery`；`ManagedDownloadExecutionTest#synchronousSubmissionFailureMarksFailedCleansUpAndPropagates`；`LegacyDownloadChannelTest#legacySubmissionExceptionDoesNotLeakRegistration` |
| T40 | `DownloadChannelContractTest#t40LegacyCancelAndFullShutdownRaceInterruptsOnce`（固定 `System.nanoTime()` 截止时间，超时经共享引用传回测试线程）；`ManagedDownloadExecutionTest#shutdownAndPublicCancellationSendOneEffectiveSignal` |
| T41 | `DownloadChannelContractTest#t41ShutdownWhileLegacySubmissionPausedBeforeExecutorAcceptanceCancelsHandle` |
| T42 | 复用 `LegacyDownloadChannelTest#shutdownBeforeLegacyFutureBindingCompletesHandle` |
| T43 | `ManagedDownloadExecutionTest#shutdownRacingSubmissionCancelsWithoutLeakingRegistration`、`#workerStartAndShutdownHaveSingleLinearizationPoint` |
| T44 | `DownloadChannelContractTest#t09LegacyRunningCancellationBlocksSuccessorUntilCleanupExits`、`#t16ManagedRunningCancellationKeepsCancellingAndRegistrationUntilExit`；`ManagedDownloadExecutionTest#cancellationKeepsCancellingUntilSupplierExitsAndNextTaskIsClean` |

### 反向变异验证

- M1：将 `TaskLane.DOWNLOAD` 临时转入独立 `javaExecutor`，绕过共享下载队列。隔离副本编译通过；`t01`、`t02`、`t03` 均失败（实际顺序不再为 `[A, B, C, D]` 或首任务释放前排队任务已开始）。
- M2：在 `shutdownManagedDownloads()` 中错误同时设置 `downloadChannelShutdown = true`。隔离副本编译通过；`t22`、`t23`、`t25` 失败（部分关闭后旧排队/旧新提交不再执行，旧 FX 回调被错误抑制）。
- M3：移除 `whileDownloadChannelOpen` 的执行时关闭检查。隔离副本编译通过；`t30ToT32`、`LegacyDownloadChannelTest#legacySuccessQueuedOnFxIsSuppressedAfterShutdown`、`#legacyFailureQueuedOnFxIsSuppressedAfterShutdown` 失败（关闭后旧 FX 回调被错误交付）。
- M4：删除 `LegacyDownloadRun.cancelFromShutdown()` 中的 `completion.cancel(false)`。隔离副本编译通过；`t27AndT28`、`LegacyDownloadChannelTest#shutdownCompletesQueuedLegacyHandleAsCancelled` 失败（旧排队句柄未按关闭协议完成取消）。
- M5：将 `shutdownDownloadChannel` finally 改为 `downloadExecutor.shutdownNow()`，对清理中的运行任务产生第二次真实中断。隔离副本编译通过；`t29`、`ManagedDownloadExecutionTest#fullShutdownDoesNotInterruptRunningCleanupTwice`、`#fullShutdownDoesNotInterruptCancelledWorkerCleanupTwice` 失败（清理阶段中断计数由 0 变为 1）。
- M6：恢复正确实现后，隔离副本 13 个相关测试类共 210 项全部通过；正式仓库未保留任何变异或插桩。

### A06a-R1 测试证据补强与隔离变异（2026-12-31）

- R1 后继任务：T14、T15、T16、T19、T35 的后继工作体统一记录工作体调用次数、成功次数、失败次数、成功结果、失败消息与句柄终态；成功/失败回调均先完成计数与结果记录再释放门闩。正常实现均为工作体 1、成功 1、失败 0、结果匹配且句柄已完成未取消。
- R1 假阳性复现：仅将上述五处后继工作体改为抛出 `IOException("probe-failed")`，旧版测试在隔离副本中 5 项全部通过；加强后的测试 5 项均失败，失败来自成功回调次数与结果断言，而不是等待超时。
- R2 受管失败 FX 交付：T25、T30–T32 均同时包含受管成功、受管失败、旧成功、旧失败四类任务。FX 阻塞期间受管成功为 `SUCCEEDED`、受管失败为 `FAILED` 且失败信息非空，活动登记为 0，业务回调与终态监听器均尚未执行；部分关闭后旧任务回调正常交付，完整关闭后四类尚未开始的业务回调均被抑制，两个旧句柄保持完成且未取消。
- R2 隔离变异：在 `ManagedDownload.deliver` 中仅让 `FAILED` 穿透关闭检查，T25 与 T30–T32 均失败，实际观察到任务 `FAILED`、受管失败错误回调 1 次、终态监听器 1 次；正确实现为 `FAILED` / 0 / 0。
- R3 活动任务重复关闭：T29 在两个旧入口的清理屏障持有期间再次执行完整关闭；T33b 覆盖受管任务的部分→部分、部分→完整、完整→完整三种重复关闭。首次关闭产生 1 次有效中断，清理阶段额外有效中断为 0，工作体只退出 1 次，受管任务保持 `CANCELLING` 至清理释放后进入 `CANCELLED`，无业务回调，活动登记归零。
- R3 隔离变异：在 `shutdownDownloadChannel()` 入口对已关闭通道再次调用 `downloadExecutor.shutdownNow()`，T29 与 T33b 均失败，实际观察到清理阶段 `cleanupInterrupts=1`。
- R4 测试基础设施：`tearDown` 不再吞掉异常，依次关闭服务与执行器、调用 `backend.close()` 与 `uiText.close()`；正常路径检查有界 `awaitTermination` 返回值，超时才以降级 `shutdownNow()` 兜底并记录失败，多个异常保留首个并将后续作为 suppressed。T40 使用固定总截止时间，中断不会重置期限，超时通过共享引用在测试线程确认。
- R4 隔离变异：移除 T40 的 `released.set(true)` 后，工作线程在 5 秒截止时间到达时产生明确失败并传回测试线程，实际失败信息为 `cancel/shutdown race worker exceeded release deadline`，没有无界挂起。
- 恢复验证：隔离副本恢复正确实现后，`DownloadChannelContractTest` 30 项、`LegacyDownloadChannelTest` 13 项、`DownloadLifecycleAcceptanceTest` 2 项，共 45 项全部通过；正式仓库仅修改本轮白名单中的测试与本文档，生产代码零修改。

## 15. A06b 统一下载登记与关闭裁决（2026-12-31）

> 基线：`5d98aae5fe0338497588ce5d749354d1e546b0f3`（PR #410）；实现提交：
> `9f1693e96c2a7b872053cb160ec017b55d03404c`；合并：`d33c4903a4f5cbc4744617396bf30855d2b57306`（PR #411）。
> 本节追加记录 A06b，不删除或改写 A01–A06a 历史证据。

- 新增包内 `DownloadChannel`，集中持有唯一下载登记锁、受管/旧任务两个活动集合、两个独立 volatile 关闭标志；
  `registerManaged`、`registerLegacy`、`removeManaged`、`removeLegacy`、`tryStartManaged`、`tryStartLegacy`、
  `closeManaged`、`closeAll` 统一登记、移除、开始裁决和关闭快照。
- 本阶段保持两种物理提交：受管任务仍使用 `downloadExecutor.execute`，旧任务仍使用
  `downloadExecutor.submit(LegacyDownloadRun)`；`LegacyDownloadRun`、`attachFuture`、
  `futureCancelRequested` 在本阶段尚未删除，A06c 才统一物理提交。
- 部分关闭 `shutdownManagedDownloads()` 只设置受管关闭标志并复制受管快照；完整关闭 `shutdown()` 在同一临界区
  设置两个关闭标志、生成不可变快照并保持运行中受管登记，锁外按先受管后旧任务逐项取消，finally 中执行
  `downloadExecutor.shutdown()`。登记锁内不执行物理提交、取消、回调、翻译或 FX 调度。
- 验收：A06b 基线核心四类共 98 项通过（`DownloadChannelContractTest` 39、
  `LegacyDownloadChannelTest` 13、`ManagedDownloadExecutionTest` 44、
  `DownloadLifecycleAcceptanceTest` 2）；B01–B16 与反向变异 M1–M7 在仓库外隔离副本验证，正式仓库生产重构
  等价完成，公共 API、取消协议和单线程下载模型保持不变。

## 16. A06c 统一物理下载提交（2027-01-01）

> 基线：`d33c4903a4f5cbc4744617396bf30855d2b57306`（PR #411）；实现提交：
> `1adf0a3166d37fb3af856e6d422c84bb1bf439c4`；合并：`d15698d657c99f7c1f68d44297acf70507bba5a9`（PR #412）。

- `DownloadChannel` 收敛为单一 `LinkedHashSet<Entry>` 活动集合，两个内部实现为 `ManagedDownload` 与
  `LegacyDownloadAdapter`；受管任务和旧任务都经同一 `DownloadChannel.submit(entry)` 登记，在释放通道锁后
  只执行 `executor.execute(entry.futureTask())`。前端唯一物理下载提交点为 `DownloadChannel.java:89`。
- 新增包内 `LegacyDownloadAdapter`：构造时创建唯一 `CompletableFuture` 和唯一 `FutureTask`，保留旧入口
  `AsyncTaskHandle` 逻辑句柄；删除 `LegacyDownloadRun`、`attachFuture`、`futureCancelRequested` 与旧
  `downloadExecutor.submit(run)`。`DownloadTaskRunner` 只保留 `startManaged`，`Start` 已删除。
- 后续关闭测试改为通过注入的 `FutureTaskFactory` 暂停/观察物理取消，`PausingCancelExecutor.newTaskFor`
  改为抛出 `AssertionError`，防止未来悄悄恢复 `executor.submit` 的二次包装。
- A06c 初次落地时还存在两项审核发现：`LegacyDownloadAdapter` 的注销与 `newTask` 业务通知是两个独立的
  `completion.whenComplete` 回调，JDK 25 下错误通知可能先于注销执行；`cancelForShutdown()` 忽略
  `completion.cancel(false)` 的实际返回值，可能中断已经完成业务的错误翻译。两项由 A06c-R1 修复，见第 17 节。
- 验收：`DownloadChannelContractTest` 42、`LegacyDownloadChannelTest` 13、
  `ManagedDownloadExecutionTest` 44、`DownloadLifecycleAcceptanceTest` 2，共 101 项核心测试通过；13 类关联
  回归 194 项通过；全量 3250 tests / 3183 passed / 67 skipped / 0 failures / 0 errors。隔离变异 M1–M8
  均完成并恢复，正式仓库无生产故障注入。

## 17. A06c-R1 完成注销与迟到中断修复（2027-01-01）

> 基线：`d15698d657c99f7c1f68d44297acf70507bba5a9`（PR #412）；实现提交：
> `422fcacfedc2f64f3517c82c272af3d20f94b653`；合并：`9c35e1c76a899df8ba00458431d3864b09a9f85d`（PR #413）。

- R1 修复：`LegacyDownloadAdapter` 新增由 `completion.whenComplete(...)` 返回的
  `CompletionStage<T> afterRemoval`；`FrontendServices.newTask` 新增私有重载，区分原始逻辑 `completion` 与
  业务通知阶段 `notifications`。旧入口仍把原始 `completion` 传给 `AsyncTaskHandle`，但只订阅
  `adapter.afterRemoval()` 触发错误翻译、日志和 FX 投递，从而固定顺序：
  `原始 CompletableFuture 完成 → DownloadChannel.remove → 错误翻译/日志 → FX 投递`。
- R2 修复：`LegacyDownloadAdapter.cancelForShutdown()` 在监视器外执行
  `boolean cancelledCompletion = completion.cancel(false)`，仅当 `cancelledCompletion && cancelFuture` 时才
  调用 `futureTask.cancel(true)`；已完成正常/异常任务的关闭快照不再物理中断其错误翻译。
- 回归证据：新增 `completedLegacyFailureIsRemovedBeforeErrorTranslation` 与
  `shutdownSnapshotDoesNotInterruptCompletedLegacyFailureTranslation`，均同时覆盖 `runDownload` 与
  `run(TaskLane.DOWNLOAD)`。修复前两个入口分别观察到 `activeLegacyDownloadCount=1` 与
  `translationInterrupts=1`；修复后两个窗口均为登记 0（快照窗口受管登记为 1 且最终归零）、中断 0、日志 1、
  业务回调 0。
- 隔离变异：M1 恢复 A06c 原始行为，两项新测试均失败；M2 仅修复 R1，快照窗口仍报告翻译中断 1；M3 仅修复
  R2，完成窗口仍报告登记 1；M4 两项同时修复后 15/15 通过；M5 永久禁用旧任务物理取消，原运行中关闭中断
  测试失败；M6 恢复正确实现后正式工作区 15/15 通过。正式仓库无变异残留。
- 最终统计：`LegacyDownloadChannelTest` 15 项；核心四类每轮 103 项、连续三轮均通过；13 类关联回归 196 项；
  全量 3252 tests / 3185 passed / 67 skipped / 0 failures / 0 errors。

## 18. A07 最终兼容入口清单（2027-01-01）

> 审计基线：`9c35e1c76a899df8ba00458431d3864b09a9f85d`（PR #413）。本轮只改测试与设计文档，生产代码零修改。
> 调用数口径：生产数为 `src/main` 中排除方法声明、注释和内部转发后的人工分类计数；测试数为测试源码按方法名
> 源码命中数（含间接调用、重载合计和 teardown），仅用于证明测试入口仍在，不等同于运行时调用次数。

分类：**A** 已正式迁移；**B** 保留公共兼容 API；**C** 已删除内部入口；**D** 通用异步任务机制；**E** 后续阶段再处理。

### 18.1 当前生产调用统计与唯一下载物理提交点

- `runDownload` 正式生产业务调用 3 处：`ContentDownloadViewModel` 2 处（`downloadContent`、`installModpack`），
  `InstanceContentViewModel` 1 处（`updateInstanceMod`）。`FrontendServices.runDownload` 是方法声明，不计业务调用。
- `DownloadTaskRunner.startManaged` 正式生产业务调用 3 处：`ContentDownloadViewModel` 2 处（内容安装、实例 Mod
  更新），`VersionInstallViewModel` 1 处（版本安装）。
- `DownloadTask.createManaged` 生产调用 1 处：`DownloadTaskRunner.startManaged`；`startManagedDownload` 生产调用 1 处：
  `DownloadTask.createManaged` 之后的 `DownloadTaskRunner` 委托。
- `TaskLane.DOWNLOAD` 的外部生产业务调用为 0；`FrontendServices.runDownload` 内部转发 1 处，`FrontendServices.run`
  统一按 `DOWNLOAD` 特判进入旧下载路径。其他 `run*` 方法的 lane 转发不计入下载调用点。
- `FrontendServices.executor.submit` 仅用于非下载通用 lane（`FrontendServices.java:445`），不是下载旁路；下载物理
  提交唯一位于 `DownloadChannel.java:89` 的 `executor.execute(entry.futureTask())`，由 `DownloadChannel` 独占调用。
- `downloadExecutor` 仍由 `FrontendServices.newDownloadExecutor()` 创建为单线程、线程名 `caml-download-worker`；
  `DownloadTaskRunner`、`ManagedDownload`、`LegacyDownloadAdapter` 不创建线程或执行器。目录扫描继续使用独立
  `directoryScanExecutor`。

### 18.2 前端、任务与通用机制逐项清单

| 分类 / 原始入口 | 当前签名 | 当前生产调用者 | 生产数 | 测试数 | 当前目标路径 | 当前取消协议 | 可见 DownloadTask | 捕获 DownloadTaskSnapshot | 冻结 ContentInstallTarget | 保留/删除原因 | 后续方向 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| A `DownloadsViewModel.startVersionInstallNow` 显式快照 | `startVersionInstallNow(InstallRequest, DownloadTaskSnapshot, Consumer<DownloadTask>)` | `DownloadsView` | 1 | 15（同名重载合计） | `VersionInstallViewModel` → `DownloadTaskRunner.startManaged` → `DownloadChannel` | `DownloadTask.cancel()` → `Control.cancel()` → `ManagedDownload.handleCancelResult` | 是 | 是，调用方传入 | 不适用（版本安装无 `ContentInstallTarget`） | 正式版本安装路径 | 保持正式迁移 |
| B `DownloadsViewModel.startVersionInstallNow` 无快照 | `startVersionInstallNow(InstallRequest, Consumer<DownloadTask>)` | 无正式页面；兼容调用方 | 0 | 15（同名重载合计） | 同上，`VersionInstallViewModel` 入队前捕获快照 | 受管 `DownloadTask` 取消协议 | 是 | 是，入队前自行捕获 | 不适用 | 保留公共兼容重载 | 仅在确认外部调用消失后评估收拢 |
| B `DownloadsViewModel.startVersionInstall` | `startVersionInstall(InstallRequest, Consumer<DownloadTask>, Consumer<JavaCompatibilityCheck>, Consumer<String>)` | 无 | 0 | 22 | Java 检查后进入同一受管版本安装路径 | 受管 `DownloadTask` 取消协议 | 是 | 是，检查完成后重新捕获 | 不适用 | 保留 Java 兼容提示兼容入口 | 保持兼容，不改变检查代次语义 |
| A `VersionInstallViewModel.startVersionInstallNow` 显式快照 | package-private 同签名 | `DownloadsViewModel` | 1 | 15（经公共入口间接） | `DownloadTaskRunner.startManaged` → `FrontendServices.startManagedDownload` | 受管 `Control.executionToken()` | 是 | 是 | 不适用 | 正式内部路径 | 保持 |
| B `VersionInstallViewModel.startVersionInstallNow` 无快照 | package-private 同签名 | `DownloadsViewModel` | 1 | 15（经公共入口间接） | 捕获快照后进入受管路径 | 受管 `DownloadTask` 取消协议 | 是 | 是 | 不适用 | 保留公共兼容无快照路径 | 后续与公共重载一起评估 |
| B `VersionInstallViewModel.startVersionInstall` | package-private 同签名 | `DownloadsViewModel` | 1 | 22 | Java 检查完成后进入受管路径 | 受管 `DownloadTask` 取消协议 | 是 | 是 | 不适用 | 保留兼容检查流程 | 保持 |
| B `DownloadsViewModel.startContentInstall` String 实例名 | `startContentInstall(ModContentType, ModFile, String, Consumer<ModDownloadResult>, Consumer<String>)` | `ContentDetailViewModel.install`（兼容转发）；正式页面直接调用 0 | 1（兼容转发）；正式页面直接 0 | 19（含内部 String 入口） | `ContentDownloadViewModel.startContentInstall` → 构造 `ContentInstallTarget` → 受管路径 | 受管 `DownloadTask.cancel()` | 是 | 是 | 是，由当前设置派生后冻结 | 保留 String 实例名公共兼容入口 | 正式页面继续使用 `ContentInstallTarget` |
| A `DownloadsViewModel.startContentInstallAtTarget` | `startContentInstallAtTarget(ModContentType, ModFile, ContentInstallTarget, Consumer<ModDownloadResult>, Consumer<String>)` | `ContentDetailViewModel.installAtTarget` | 1 | 3 | `ContentDownloadViewModel.startContentInstallAtTarget` → `DownloadChannel` | 受管 `DownloadTask.cancel()` | 是 | 是 | 是，显式目标 | 正式内容安装路径 | 保持 |
| B `ContentDetailViewModel.install` String 实例名 | `install(ModFile, String, Consumer<ModDownloadResult>, Consumer<String>)` | 无（被调用 0；向 `DownloadsViewModel.startContentInstall` 兼容转发） | 0 | 0 直接；经 `DownloadsViewModel` 兼容链间接 | `DownloadsViewModel.startContentInstall` → 受管路径 | 受管 `DownloadTask.cancel()` | 是 | 是 | 是（由当前设置派生） | 保留公共 String 兼容入口 | 正式页面已改用 `installAtTarget` |
| A `ContentDetailViewModel.installAtTarget` | `installAtTarget(ModFile, ContentInstallTarget, Consumer<ModDownloadResult>, Consumer<String>)` | `ModDetailView` | 1 | 3（间接） | `DownloadsViewModel.startContentInstallAtTarget` → 受管路径 | 受管 `DownloadTask.cancel()` | 是 | 是 | 是，页面捕获并传入 | 正式内容详情路径 | 保持 |
| B `ContentDownloadViewModel.startContentInstall` String 实例名 | package-private 同签名 | `DownloadsViewModel` | 1 | 19（含公共入口） | 构造目标后进入受管路径 | 受管 `DownloadTask.cancel()` | 是 | 是 | 是 | 兼容 String 语义 | 保持至兼容入口收拢 |
| A `ContentDownloadViewModel.startContentInstallAtTarget` | package-private 同签名 | `DownloadsViewModel.startContentInstallAtTarget`（正式转发）、类内 `startContentInstall`（兼容转换） | 2（1 正式转发 + 1 类内兼容转换） | 3 | `startContentInstallWork` → `DownloadTaskRunner.startManaged` → `DownloadChannel` | 受管 `DownloadTask.cancel()` | 是 | 是 | 是 | 正式受管内容安装 | 保持 |
| B `ContentDownloadViewModel.downloadMod` | package-private 旧签名 | `DownloadsViewModel.downloadMod` | 1 | 52（同名源码命中） | `runDownload` → `LegacyDownloadAdapter` → `DownloadChannel.submit` → `executor.execute` | `AsyncTaskHandle.cancel()` 加调用方 `DownloadCancellationToken` | 否 | 是，入口捕获 | 不适用（Path + 布尔隔离） | 保留公共 `AsyncTaskHandle` 兼容路径 | 不六态化，后续整体迁移评估 |
| B `ContentDownloadViewModel.downloadContent` | package-private 旧签名 | `DownloadsViewModel.downloadContent`、`ContentDownloadViewModel.downloadMod` | 2 | 20（同名源码命中） | 同上 | `AsyncTaskHandle.cancel()` 加调用方令牌 | 否 | 是 | 不适用 | 保留公共兼容路径 | 同上 |
| B `ContentDownloadViewModel.installModpack` | package-private 旧签名 | `DownloadsViewModel.installModpack` | 1 | 4（同名源码命中） | 同上 | `AsyncTaskHandle.cancel()` 加调用方令牌 | 否 | 是 | 不适用（显式 Path/实例名） | 保留旧整合包兼容路径 | 同上 |
| B `DownloadsViewModel.downloadMod` | public 旧签名 | 无正式页面；公共兼容 API | 0 | 52（同名源码命中） | `ContentDownloadViewModel.downloadMod` → `runDownload` | `AsyncTaskHandle.cancel()` + 调用方令牌 | 否 | 是 | 不适用 | 保留公共兼容 API；正式内容页已迁移 | 后续按外部调用评估废弃；本轮不删除 |
| B `DownloadsViewModel.downloadContent` | public 旧签名 | 无正式页面；公共兼容 API | 0 | 20（同名源码命中） | `ContentDownloadViewModel.downloadContent` → `runDownload` | `AsyncTaskHandle.cancel()` + 调用方令牌 | 否 | 是 | 不适用 | 保留公共兼容 API | 同上 |
| B `DownloadsViewModel.installModpack` | public 旧签名 | 无正式页面；公共兼容 API | 0 | 4（同名源码命中） | `ContentDownloadViewModel.installModpack` → `runDownload`；成功前通知安装监听器 | `AsyncTaskHandle.cancel()` + 调用方令牌 | 否 | 是 | 不适用 | 保留公共兼容 API | 同上 |
| E `InstanceContentViewModel.updateInstanceMod` | package-private 旧签名 | `HomeViewModel.updateInstanceMod` 兼容转发 | 1（仅兼容层） | 186（`updateInstanceMod` 全测试源码命中，含后端） | `runDownload` → `BackendInstances.updateInstanceMod` 旧重载 | `AsyncTaskHandle.cancel()`；后端锁内新建令牌 | 否 | 否 | 否（Path + 实例名） | 正式管理页已走 `startModUpdate`，旧链仅保留兼容 | B01 前不改；后续迁移或外部调用清理 |
| E `HomeViewModel.updateInstanceMod` | public 旧签名 | 无正式页面；公共兼容 API | 0 | 186（同名源码命中，含后端） | 转发 `InstanceContentViewModel.updateInstanceMod` | `AsyncTaskHandle.cancel()` | 否 | 否 | 否 | 保留旧管理页 Mod 更新公共入口 | 后续迁移评估；不得描述为受管六态 |
| B/D `FrontendServices.runDownload` | `runDownload(String, IoSupplier<T>, Consumer<T>, Consumer<String>)` | `ContentDownloadViewModel` 2 处、`InstanceContentViewModel` 1 处 | 3 | 95（同名源码命中） | `run(TaskLane.DOWNLOAD)` → `submitLegacyDownload` → `LegacyDownloadAdapter` → `DownloadChannel` | `AsyncTaskHandle.cancel()`；逻辑取消与物理 FutureTask 分离 | 否 | 由调用方/业务体决定 | 不适用 | 公共兼容入口；统一物理通道不改变其 `AsyncTaskHandle` 合同 | 保持；后续按调用方迁移 |
| D `FrontendServices.run(TaskLane, ...)` | `run(TaskLane, String, IoSupplier<T>, Consumer<T>, Consumer<String>)` | 9 个内部 `run*` 转发（含 `runDownload`） | 9（内部转发） | 14（`TaskLane.DOWNLOAD` 源码命中） | `DOWNLOAD` 特判进旧通道；`DIRECTORY_SCAN` 使用独立执行器；其他 lane 使用各自执行器 | `AsyncTaskHandle.cancel()` | 否 | 不适用（通用任务） | 不适用 | 通用异步任务机制；`DOWNLOAD` 不得再落入普通 `submit` | 保持其他 lane 行为 |
| B `FrontendServices.submitDownloadTask` | `submitDownloadTask(String, DownloadTask.Control, IoSupplier<T>, Consumer<T>, Consumer<String>)` | 无生产调用；测试/外部兼容 | 0 | 72（同名源码命中） | `createManagedDownload` → `submitManagedDownload` → `DownloadChannel` | 调用方提供的 `DownloadTask.Control` | 是（调用方任务） | 不适用（不捕获策略） | 不适用 | 保留公共受管提交兼容 API | 保持 |
| A `FrontendServices.startManagedDownload` | 原签名 | `DownloadTaskRunner.startManaged` | 1 | 23（同名源码命中） | `createManagedDownload` → `register` → `DownloadChannel.submit` → `executor.execute` | `ManagedDownload` 绑定 `Control` | 是 | 不适用（调用方传入） | 不适用 | 正式受管提交入口 | 保持 |
| B `FrontendServices.shutdownManagedDownloads` | `void shutdownManagedDownloads()` | 无生产调用；测试/外部关闭 | 0 | 17（同名源码命中） | `DownloadChannel.closeManaged()` → 取消受管条目 | 受管 `Control.requestCancel()` / `futureTask.cancel` | 不适用（关闭 API） | 不适用 | 不适用 | 保留部分关闭公共 API；不关闭旧入口与执行器 | 保持 |
| A `FrontendServices.shutdown` | `void shutdown()` | `MainViewModel.shutdown` | 1 | 103（测试源码 `shutdown()` 命中，含 teardown） | `shutdownDownloadChannel()` → `DownloadChannel.closeAll()` → 取消快照 → `downloadExecutor.shutdown()` | 受管/旧任务关闭协议；清理期禁止二次真实中断 | 不适用（关闭 API） | 不适用 | 不适用 | 应用退出正式路径 | 保持 |
| A `FrontendServices.shutdownDownloadChannel` | private | `FrontendServices.shutdown` | 1 | 0 直接；经关闭测试间接 | `DownloadChannel.closeAll()` → `cancelEntries(managed)` → `cancelEntries(legacy)` → finally `downloadExecutor.shutdown()` | `Entry.cancelForShutdown()`，逐项异常隔离 | 不适用 | 不适用 | 不适用 | 内部实现；锁外取消、finally 关闭执行器 | 保持 |
| A `tryStartManagedDownload` / `removeActiveManagedDownload` / `isManagedDownloadsShutdown` | package-private 原签名 | `ManagedDownload`、`FrontendServices` 内部 | 多处内部调用 | 由受管测试间接覆盖 | `DownloadChannel.tryStart` / `remove` / `isManagedDownloadsShutdown` | 受管状态机 | 不适用 | 不适用 | 不适用 | 内部受管生命周期 API | 保持 |
| B `activeManagedDownloadCount` | `public int activeManagedDownloadCount()` | 无生产调用；诊断/测试 | 0 | 106（同名源码命中） | `DownloadChannel.activeManagedCount()` | 只读观测 | 不适用 | 不适用 | 不适用 | 保留公共只读观测 API | 保持 |
| B `submitLegacyDownload` | private `FrontendServices.submitLegacyDownload` | `run(TaskLane.DOWNLOAD)` | 1 | 0 直接；经旧入口测试间接 | `LegacyDownloadAdapter` 构造 → `DownloadChannel.submit` → `newTask(completion, afterRemoval, FutureTask)` | `AsyncTaskHandle.cancel()` 与共享 `FutureTask` | 否 | 由调用方决定 | 不适用 | 旧公共入口的内部桥接实现 | 随 `runDownload` 保留；不得恢复旧 `LegacyDownloadRun` |
| A `DownloadTaskRunner.startManaged` | package-private 原签名 | `ContentDownloadViewModel` 2 处、`VersionInstallViewModel` 1 处 | 3 | 22（`startManaged` 源码命中） | `DownloadTask.createManaged` → `FrontendServices.startManagedDownload` → `DownloadChannel` | `Control.executionToken()` / `DownloadTask.cancel()` | 是 | 调用方提供 | 调用方提供 | 正式受管任务构造入口；`start`/`Start` 已删除 | 保持 |
| A `DownloadTaskRunner.Work<T>` | package-private 函数式接口 | `ContentDownloadViewModel`（3 个 lambda：安装 2 分支 + Mod 更新 1）、`VersionInstallViewModel`（1 个 lambda） | 4 个 lambda 表达式（2 个生产类）；`startManaged` 调用点 3 | 22（经 `startManaged` 测试） | `ManagedDownload` 工作体 | 受管令牌与 `Control` | 是（所属受管任务） | 调用方工作体负责 | 调用方工作体负责 | 正式工作体接口 | 保持 |
| B `DownloadTask` 独立构造与直写 API | `DownloadTask(String, Object[], String, DownloadTelemetry, DownloadCancellationToken)`；`attach`、`complete`、`fail`、`markCancelled` | 无生产调用；独立任务/测试兼容 | 0 公共构造直调；`createManaged` 内部使用私有构造 | 13（`new DownloadTask` 命中）、13（`attach`）、15（`markCancelled`）、34（`.complete()` 名称命中）、19（`.fail(` 名称命中） | 非受管独立任务对象，不经 `DownloadChannel` | `DownloadTask.cancel()` 的 `cancelAction` / `token.cancel()`；受管直写被拒绝 | 是（调用方创建的对象） | 不适用（不捕获策略） | 不适用 | 保留独立任务兼容能力和测试 API；不得删除公共构造器 | 保持兼容，不从 View 构造 |
| A `DownloadTask.createManaged` | `public static Managed createManaged(String, Object[], String)` | `DownloadTaskRunner.startManaged` | 1 | 59（同名源码命中） | 创建六态任务/Control/Telemetry，随后被 `DownloadChannel` 登记 | `Control.executionToken()` / `bindCancelAction` | 是 | 不适用（快照由安装入口另行捕获） | 不适用 | 正式受管任务创建入口 | 保持 |
| A `ManagedDownload` 构造、终态与交付 | package-private 构造；private `finishTerminal` / `deliver` | `FrontendServices.createManagedDownload` 及受管执行内部 | 1（每任务构造）；终态内部调用 | 由 `ManagedDownloadExecutionTest` 44 项等覆盖 | 受管任务工作体、终态注销与 FX 交付 | `handleCancelResult` → `FutureTask.cancel`；关闭用 `cancelForShutdown` | 是（承载对象） | 不适用（由上层任务持有） | 不适用 | 正式受管生命周期实现 | 保持；`finishTerminal` 真实工作退出后移除登记 |
| B `DownloadTelemetry()` 公共无参构造 | `public DownloadTelemetry()` | 无生产调用；独立遥测/测试 | 0 | 51（`new DownloadTelemetry` 命中，含内部构造） | 独立遥测状态机，不经 `DownloadChannel` | 不适用（无任务取消） | 否（独立遥测） | 不适用 | 不适用 | 保留独立遥测兼容 API | 保持；View 只读快照 |
| A `DownloadTelemetry(DownloadTaskLifecycle)` / `(DownloadTaskLifecycle, boolean)` | package-private 原签名 | `DownloadTask.createManaged` 使用 `(lifecycle, false)`；单参无生产调用 | 1（内部构造） | 51（含新构造调用） | 受管任务遥测，随 `DownloadTaskLifecycle` 六态投影 | 不适用（遥测不持有取消权） | 是（随受管任务） | 不适用 | 不适用 | 内部遥测构造；`false` 禁止直写终态 | 保持 |
| B/D `AsyncTaskHandle` 公共构造与句柄 API | `AsyncTaskHandle(CompletableFuture<T>, Future<?>)`、`cancelled()`、`cancel()`、`isCancelled()`、`isDone()` | `FrontendServices.newTask`、`GameDirectoryViewModel`、旧下载/扫描/通用 lane 内部 | 3 处构造；7 处 `cancelled()`；多处取消调用 | 249（`AsyncTaskHandle` 测试源码命中，含构造/取消/状态） | 通用异步句柄；旧下载经 `LegacyDownloadAdapter` 指向共享 `FutureTask` | `completion.cancel(true)` + `running.cancel(true)`；JDK 25 重复取消返回值保持既有行为 | 否（本身不是 `DownloadTask`） | 不适用 | 不适用 | 保留通用异步机制；旧入口取消不回写调用方令牌 | 保持；不得假定其自动六态化 |
| C `tryStartLegacyDownload` / `unregisterLegacyDownload` | 已删除 | 无 | 0 | 0 直接 | 已由 `DownloadChannel.tryStart` 与 `CompletionStage afterRemoval` 注销取代 | 不适用（已删除） | 不适用 | 不适用 | 不适用 | A06c 删除旧内部方法；不再恢复 | 保持删除 |
| C `LegacyDownloadRun`、`attachFuture`、`futureCancelRequested` | 已删除 | 无 | 0 | 0（仅架构测试检查不得恢复） | 由 `LegacyDownloadAdapter` + `DownloadChannel.Entry` 取代 | 单一 `FutureTask`；`cancelForShutdown` 按 `completion.cancel(false)` 裁决 | 不适用（已删除） | 不适用 | 不适用 | A06c 删除迟绑定状态机 | 保持删除 |
| C `DownloadTaskRunner.start` / `DownloadTaskRunner.Start<T>` | 已删除 | 无 | 0 | 0 调用；1 条架构断言 | 由 `startManaged` / `ManagedDownload` 取代 | 不适用（已删除） | 不适用 | 不适用 | 不适用 | A05 删除旧 Runner 契约，生产调用已为零 | 保持删除 |

### 18.3 后端兼容重载、构造器与 setter

| 分类 / 原始入口 | 当前签名 | 当前生产调用者 | 生产数 | 测试数 | 当前目标路径 | 当前取消协议 | 可见 DownloadTask | 捕获 DownloadTaskSnapshot | 冻结 ContentInstallTarget | 保留/删除原因 | 后续方向 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| B `BackendDownloads.downloadMod`（3 重载） | 5/6 参数旧签名 + 7 参数显式快照签名 | 无生产调用；公共兼容 API | 0 | 52（`downloadMod` 测试源码命中） | `ModService.download` / `captureTaskSnapshot` 或显式快照 | 5 参内部新建令牌；6/7 参使用调用方令牌 | 否（同步后端返回结果） | 是（5/6 参捕获，7 参显式） | 不适用（显式 `Path`/实例名） | 保留公共后端下载兼容 API | 保持；前端正式内容页走显式目标 |
| B `BackendDownloads.downloadContent`（3 重载） | 6/7 参数旧签名 + 8 参数显式快照签名 | `ContentDownloadViewModel.downloadContentNow` 调用 8 参显式重载 | 1 | 20（`downloadContent` 测试源码命中） | `ModService.download` | 6 参内部新建令牌；7/8 参使用调用方令牌 | 否 | 是（6/7 参捕获，8 参显式） | 不适用 | 保留公共重载；新代码需显式快照 | 保持 |
| B `BackendDownloads.installModpack`（2 重载） | 5 参数旧签名 + 6 参数显式快照签名 | `ContentDownloadViewModel.installModpackNow` 调用 6 参显式重载 | 1 | 4（`installModpack` 测试源码命中） | `ModpackInstaller.install` | 调用方令牌 | 否 | 是（5 参捕获，6 参显式） | 不适用（Path/实例名） | 保留公共整合包 API | 保持 |
| B/A `BackendDownloads.installInstance`（3 重载） | 3/4 参数旧签名 + `InstallRequest, VersionIsolationMode, DownloadTaskSnapshot, DownloadListener, DownloadCancellationToken` | `VersionInstallViewModel` 调用 5 参显式快照重载 | 1（显式）；旧 2 个为 0 | 6（`installInstance` 测试源码命中） | `LoaderInstallDispatcher.installNew` | 调用方令牌；旧重载捕获快照后委托显式版 | 否 | 旧重载捕获，显式版传入 | 不适用（`InstallRequest` 已含目录/实例） | 显式版为正式；旧重载保留兼容 | 保持公共签名 |
| B `installVersion`（3 个，13 旧重载之一） | 3/4/5 参数旧签名 | 0 生产调用 | 0 | 3（测试源码命中） | `installLegacy` → `installInstance(...snapshot...)` | 5 参调用方令牌；3/4 参内部新建 | 否 | 是（`installLegacy` 捕获） | 不适用 | 保留公共兼容安装重载 | 后续按外部 API 使用评估 |
| B `installFabricVersion`（2 个，13 旧重载之一） | 6/7 参数旧签名 | 0 生产调用 | 0 | 1 | 同上，Fabric spec，FULL | 7 参调用方令牌；6 参内部新建 | 否 | 是 | 不适用 | 保留公共兼容安装重载 | 同上 |
| B `installForgeVersion`（2 个，13 旧重载之一） | 5/6 参数旧签名 | 0 生产调用 | 0 | 1 | 同上，Forge spec | 6 参调用方令牌；5 参内部新建 | 否 | 是 | 不适用 | 保留公共兼容安装重载 | 同上 |
| B `installNeoForgeVersion`（2 个，13 旧重载之一） | 5/6 参数旧签名 | 0 生产调用 | 0 | 1 | 同上，NeoForge spec | 6 参调用方令牌；5 参内部新建 | 否 | 是 | 不适用 | 保留公共兼容安装重载 | 同上 |
| B `installQuiltVersion`（2 个，13 旧重载之一） | 6/7 参数旧签名 | 0 生产调用 | 0 | 1 | 同上，Quilt spec | 7 参调用方令牌；6 参内部新建 | 否 | 是 | 不适用 | 保留公共兼容安装重载 | 同上 |
| B `installForgeOptiFineVersion`（2 个，13 旧重载之一） | 6/7 参数旧签名 | 0 生产调用 | 0 | 1 | 同上，Forge+OptiFine spec；NONE/FULL 由后端解析 | 7 参调用方令牌；6 参内部新建 | 否 | 是 | 不适用 | 保留公共兼容安装重载 | 同上 |
| B `installOptiFineVersion`（2 个，现有额外重载） | 5/6 参数旧签名 | 0 生产调用 | 0 | 2 | `installLegacy`，OptiFine spec | 6 参调用方令牌；5 参内部新建 | 否 | 是 | 不适用 | 保留公共兼容安装重载（不计入 A01 的 13 个旧重载） | 同上 |
| B `BackendInstances.updateInstanceMod` 旧重载 | 5 参数旧签名 | `InstanceContentViewModel.updateInstanceMod` 兼容链 | 1（兼容层） | 186（同名源码命中，含显式重载） | `InstanceInstallLock` → `updateInstanceModLocked` | 锁内 `new DownloadCancellationToken()`；不接收调用方令牌 | 否 | 否 | 否（后端 `configuredModIsolation()`） | 保留旧管理更新兼容 API；正式页面已走 `startModUpdate` | 后续迁移旧链或保留公开兼容签名 |
| A `BackendInstances.updateInstanceMod` 显式重载 | 7 参数显式隔离模式与令牌 | `ContentDownloadViewModel.startModUpdate` | 1 | 186（同名源码命中） | `InstanceInstallLock` → `ModUpdateTransaction`（显式 `ModFile`） | 调用方 `Control.executionToken()`；任务取消透传 | 由前端受管任务登记 | 否（显式 `ModFile`，不捕获下载策略） | 是（前端 `ContentInstallTarget` 展开为目录/实例/隔离） | 正式管理页 Mod 更新路径 | 保持 |
| B `BackendDownloads` / `BackendInstances` 旧构造器、setter 与 `CAMLBackend(BackendConfig)` | package-private 构造器；public `setInstallerApproval` / `setDownloadConcurrency` / `setArchiveExtractionLimits` / `setDownloadSource`；public `CAMLBackend(BackendConfig)` | `CAMLBackend` 组装、设置与运行路径 | 组装/设置路径使用（生产非下载入口） | `setInstallerApproval` 3、`setDownloadConcurrency` 30、`setArchiveExtractionLimits` 35、`setDownloadSource` 48、`CAMLBackend` 210（源码命中） | 后端 facade 组装/设置持久化 | 不适用（非任务取消） | 否 | 不适用 | 不适用 | 保留公共构造器与 setter；不得改可见性或删除 | 保持 |

### 18.4 已删除内部入口与保留公共 API 结论

- 已删除且不得恢复：`DownloadTaskRunner.start`、`DownloadTaskRunner.Start<T>`、`LegacyDownloadRun`、`attachFuture`、
  `futureCancelRequested`、旧 `FrontendServices.tryStartLegacyDownload`/`unregisterLegacyDownload` 及
  `downloadExecutor.submit(run)` 旧物理提交。`LegacyDownloadRun`、`attachFuture`、`futureCancelRequested` 的
  防恢复检查限定于 `FrontendServices`、`DownloadChannel`、`LegacyDownloadAdapter` 及其嵌套类型，不全局禁止无关
  业务类型使用同名成员；`DownloadTaskRunner.start`/`Start` 继续由既有精确断言约束。
- 仍存在且必须按公共兼容 API 对待：`AsyncTaskHandle`、`FrontendServices.runDownload`/`run(TaskLane...)`/
  `submitDownloadTask`/`shutdownManagedDownloads`/`activeManagedDownloadCount`、`DownloadsViewModel.downloadMod`/
  `downloadContent`/`installModpack`、`ContentDownloadViewModel` 对应包内旧方法、`InstanceContentViewModel`/
  `HomeViewModel.updateInstanceMod` 旧链、`BackendDownloads` 全部旧重载与构造器/setter、`BackendInstances` 旧重载、
  `DownloadTask` 独立构造器和直写 API、`DownloadTelemetry()` 独立构造器。
- 统一物理提交不等于全部旧入口六态化：旧 `AsyncTaskHandle` 路径仍不创建可见 `DownloadTask`，仍由
  `LegacyDownloadAdapter` 管理 `CompletableFuture`/`FutureTask`；受管任务仍走 `ManagedDownload` 六态生命周期。
- 正式生产调用仍只有 3 处 `runDownload` 与 3 处 `DownloadTaskRunner.startManaged`；前者经统一通道但不生成
  `DownloadTask`，后者生成受管六态任务。不得将 `TaskLane.DOWNLOAD` 的公共兼容路径误记为正式页面已迁移。

## 19. A07 架构规则与验收证据（2027-01-01）

### 19.1 四条实际证据链

1. **任务列表与提交链**：`DownloadsView` → `DownloadsViewModel.startVersionInstallNow(request, snapshot, ...)` →
   `VersionInstallViewModel.startVersionInstallNow` → `DownloadTaskRunner.startManaged` →
   `DownloadTask.createManaged` → `FrontendServices.startManagedDownload`。`FrontendServices.startManagedDownload`
   先创建 `ManagedDownload` 并绑定 `Control.bindCancelAction`，随后调用 `register.accept(task)` 登记
   `DownloadTaskList`，检查任务未终态后调用 `DownloadChannel.submit(entry)`；锁内登记到唯一活动集合，锁外执行
   `downloadExecutor.execute(entry.futureTask())`。worker 进入 `ManagedDownload.runWork` 后经
   `DownloadChannel.tryStart` / `Control.tryStart()` 完成 `QUEUED -> RUNNING`，终态由 `finishTerminal`
   先从 `DownloadChannel` 移除活动登记，再交付监听器与业务回调；`DownloadTaskList` 仅保留任务展示记录。
2. **取消链**：`DownloadTask.cancel()` 对受管任务调用 `Control.cancel()`；`Control.cancel()` 通过
   `transitionCancel(true)` 原子领取并执行绑定的 `ManagedDownload.handleCancelResult`。直接调用
   `Control.requestCancel()` 只返回 `CancelResult`，不会自行执行绑定动作；`ManagedDownload.cancelForced()`
   在关闭路径中负责读取该结果并调用 `applyForcedCancelResult`/`handleCancelResult`。取消落地为
   `FutureTask.cancel(false/true)`，工作体退出后按实际结果裁决 `SUCCEEDED`/`CANCELLED`/`FAILED`。
   `AsyncTaskHandle.cancel()` 是独立链路：它取消 `CompletableFuture`、设置 `cancelled` 并取消运行 Future；
   旧下载的 `Future` 是 `LegacyDownloadAdapter` 的唯一 `FutureTask`，不经过 `DownloadTask.Control`。
3. **应用关闭链**：`MainViewModel.shutdown` 拒绝待审批 installer 请求，调用 `homeViewModel.dispose()`、
   `downloadsViewModel.disposeModUpdates()`、`settingsViewModel.shutdown()`，再调用
   `FrontendServices.shutdown()`。后者调用 `DownloadChannel.closeAll()` 在同一临界区设置两个关闭标志、生成
   不可变受管/旧任务快照并清空旧任务活动登记（运行中受管登记保留至真实退出），锁外先 `cancelEntries(managed)`
   再 `cancelEntries(legacy)`，finally 执行 `downloadExecutor.shutdown()`；随后关闭目录扫描及其他执行器。
   部分关闭 `shutdownManagedDownloads()` 只设置 `managedDownloadsShutdown` 并取消受管快照，不影响旧任务提交、
   旧任务执行器或旧 FX 回调。受管 `deliver` 检查 `isManagedDownloadsShutdown()`，旧任务
   `whileDownloadChannelOpen` 检查 `downloadChannelShutdown`；旧任务通知顺序由 `afterRemoval` 依赖阶段固定，
   受管运行登记在 `finishTerminal` 真实退出后才移除。
4. **真实文件落点链**：已有本地 HTTP + 临时目录测试提供证据——普通版本安装见
   `DownloadTaskIntegrationTest#confirmedVersionInstallPublishesInstanceOnce`、
   `#committedVersionInstallStillPublishesAfterCancellation`、`#managedVersionAndContentShareQueueAndKeepCapturedDirectoryAndIsolation`；
   内容详情 MOD 下载见 `LegacyContentApiTest#t01LegacyDownloadModPublishesFileWithoutVisibleTask`、
   `#t02LegacyDownloadContentModPublishesFileWithoutVisibleTask`、`#t04NoneIsolationWritesSharedModsDirectory`、
   `#t05FullIsolationWritesVersionModsDirectory`、`#t07CallerTokenCancellationDuringDownloadStopsPublish`、
   `#t10InvalidShaOneFailsCleanlyAndRetrySucceeds` 与 `DownloadTaskIntegrationTest#modDetailBaselineDownloadWritesToCapturedTarget`；
   整合包安装见 `LegacyContentApiTest#t13T15InstallModpackKeepsExplicitTargetWhenSettingsSwitch`、
   `#t14LegacyInstallModpackNotifiesOnceBeforeSuccess` 与
   `DownloadTaskIntegrationTest#modpackInstallKeepsCapturedDirectoryAndInstanceWhenSettingChangesDuringButtonDisable`；
   管理页单个 Mod 更新见 `ManageInstancesModUpdateTest#mainShutdownClearsManagedIndexAndCompletedUpdateWritesRealFile`、
   `#c27ClosedUpdatePageDoesNotCancelAndOtherPageEnablesSharedMod` 与 `ManagedModUpdateTest` 的成功/失败/取消用例；
   NONE/FULL 与整合包强制 FULL、目标冻结、取消/失败原文件保护均由上述真实文件测试覆盖（没有访问真实用户游戏目录）。

### 19.2 ArchUnit 规则与夹具结果

`ArchitectureBoundaryTest` 保留原有全部有效断言，并新增以下精确规则：

- `taskStateWrites()` 继续使用 `JavaAccess<?>` + `accessTargetWhere`，覆盖 `DownloadTask.Control` 全部访问、
  `DownloadTask` 的 `attach`/`complete`/`fail`/`markCancelled`、构造器 `<init>` 和 `createManaged`、
  `DownloadTelemetry` 写入/遥测方法，以及精确 owner `org.chs.camlauncher.backend.download.DownloadListener`
  的 `onProgress`、`onSummary`、`onPlanRetry`、两个 `onStage` 重载、两个 `notifyStage` 重载和 `notifyPlanRetry`。
- `DownloadTaskRunner` 仍为 package-private final 类；架构测试断言其无 `start` 方法、无 `$Start` 类型，且
  `org.chs.camlauncher.front.view..` 不依赖 `DownloadTaskRunner`。
- `DownloadChannel` 与 `LegacyDownloadAdapter` 不依赖 `javafx.scene..`、`javafx.stage..` 或
  `org.chs.camlauncher.front.view..`；`ManagedDownload` 与 `LegacyDownloadAdapter` 不依赖
  `Executors`/`ThreadPoolExecutor`/`ScheduledThreadPoolExecutor`/`ForkJoinPool`；`DownloadChannel` 同样不依赖
  执行器工厂；`LegacyDownloadAdapter` 不访问 `DownloadTask` 构造器或 `createManaged`。
- A07-R1 修正后的执行器规则按字段级访问矩阵约束精确目标
  `FrontendServices.downloadExecutor` 与 `DownloadChannel.executor`：前者只允许构造器初始化/读取并传给通道、
  `shutdownDownloadChannel` 读取后关闭；后者只允许构造器初始化与 `submit` 读取。`DownloadChannel` 的
  `ExecutorService.execute` 只能有一处且来源方法必须为 `submit`，不得以 `executor.submit` 再次包装 `Entry`；
  `checkExecutor`、`metadataExecutor`、`directoryScanExecutor` 等其他执行器不受下载专属规则影响。
- 防恢复断言明确校验生产类型不包含 `FrontendServices$LegacyDownloadRun`，且
  `FrontendServices`/`DownloadChannel`/`LegacyDownloadAdapter` 及其嵌套类型不恢复 `attachFuture` 或
  `futureCancelRequested`；同名成员在无关测试夹具中合法。状态三件套对 `DownloadPolicyStore`、
  `SettingsService`、JavaFX、View/ViewModel 和文件网络的既有精确规则保持有效。
- 生产类型导入断言覆盖五个实际 View（`TasksView`、`DownloadProgressView`、`ModDetailView`、
  `ManageInstancesView`、`JavaManagementView`）以及 `DownloadTask`、`DownloadTask.Control`、
  `DownloadTelemetry`、`DownloadListener`、`DownloadChannel`、`ManagedDownload`、`LegacyDownloadAdapter`、
  `DownloadTaskRunner` 和状态三件套，未使用 `allowEmptyShould(true)`。

夹具结果：T01–T14 在旧规则下 14 项全部漏检（8 个接口写入、2 个接口方法引用、2 个任务构造/工厂调用、
2 个任务方法引用）；扩展精确 owner/方法后全部捕获。T15–T19 复用原有违规夹具并继续捕获；T20 是无关类同名
方法合法夹具，保持无违规。T21–T32 合法夹具
（`DownloadListener.NONE`、传递 `NONE`、Lambda、接口实现、快照/状态/取消/监听器、无关同名方法、持有任务引用、
只读 `DownloadTelemetry.Snapshot`）全部无违规；每个夹具均确认已导入 `JavaClasses`。

### 19.3 A07 隔离生产变异 M1–M8

所有变异只在仓库外临时副本进行，正式仓库生产代码零修改，且每组均编译成功：

| 变异 | 注入 | 实际结果 |
|---|---|---|
| M1 | 真实 `TasksView` 增加 `listener.onStage("probe")` | `ArchitectureBoundaryTest#viewsOnlyReadTaskStateAndRequestCancellation` 失败，报告目标 `DownloadListener.onStage(java.lang.String)` |
| M2 | 真实 `TasksView` 增加 `listener::onStage` | 同一规则失败，报告 `references method DownloadListener.onStage(java.lang.String)` |
| M3 | 真实 `TasksView` 增加 `DownloadListener.notifyPlanRetry(listener)` | 同一规则失败，报告 `DownloadListener.notifyPlanRetry(DownloadListener)` |
| M4 | 真实 `TasksView` 直接 `new DownloadTask(...)` | 同一规则失败，报告目标 `<org.chs.camlauncher.front.task.DownloadTask.<init>(...)>` |
| M5 | 真实 `TasksView` 调用 `DownloadTask.createManaged(...)` | 同一规则失败，报告 `DownloadTask.createManaged(String, Object[], String)` |
| M6 | `DownloadTaskLifecycle` 增加 `DownloadPolicyStore` 字段 | `downloadStateRulesStayIndependentOfUiServicesAndPersistence` 失败，精确命中 `DownloadPolicyStore` |
| M7 | 真实 `TasksView` 增加读取 `DownloadListener.NONE`、传递 listener、读取 `task.snapshot()`、调用 `task.cancel()` 的合法方法 | `ArchitectureBoundaryTest` 21/21 通过，零误报 |
| M8 | 恢复全部临时生产文件后重跑完整架构测试 | `ArchitectureBoundaryTest` 21/21 通过 |

### 19.4 统一下载通道行为验收 T33–T50

| 编号 | 复用的实际测试与断言 |
|---|---|
| T33 | `DownloadChannelContractTest#t01ManagedFirstKeepsMixedEntriesOnOneFifoQueue`、`#t02RunDownloadFirstKeepsMixedEntriesOnOneFifoQueue`、`#t03GenericDownloadLaneFirstKeepsMixedEntriesOnOneFifoQueue`、`#c01ProductionDownloadWorkerUsesExpectedThreadName`；`DownloadLifecycleAcceptanceTest#managedAndLegacyWorkBodiesShareOneQueueAndStartInOrder`：三入口单线程 FIFO、峰值 1、线程名正确 |
| T34 | `DownloadChannelContractTest#c03LegacyAdapterUsesSameFutureTaskForExecutionAndCancellation`：执行器接收的 `Runnable`、创建工厂对象与取消目标为同一 `FutureTask` |
| T35 | `DownloadChannelContractTest.TestDownloadExecutor.newTaskFor` 与 `LegacyDownloadChannelTest.PausingCancelExecutor.newTaskFor` 均以 `AssertionError` 拒绝隐式 `submit` 包装；全量旧/新通道测试通过 |
| T36 | `DownloadChannelContractTest#t05NextWorkBodyStartsOnlyAfterPreviousWorkBodyExitsCleanup`、`#t09LegacyRunningCancellationBlocksSuccessorUntilCleanupExits`、`#t16ManagedRunningCancellationKeepsCancellingAndRegistrationUntilExit` |
| T37 | `DownloadChannelContractTest#t09LegacyRunningCancellationBlocksSuccessorUntilCleanupExits` 经 `assertLegacyRunningCancellation`（`DownloadChannelContractTest.java:2279`）：旧运行取消清理屏障期间 `activeLegacyDownloadCount() == 0`；`#t40LegacyCancelAndFullShutdownRaceInterruptsOnce` 另覆盖用户取消与完整关闭竞争仅一次有效中断 |
| T38 | `DownloadChannelContractTest#t16ManagedRunningCancellationKeepsCancellingAndRegistrationUntilExit`、`#b08FullShutdownKeepsRunningManagedRegistrationAndClearsLegacySet`：`CANCELLING` 期间受管登记保留至工作体退出 |
| T39 | `DownloadChannelContractTest#t22PartialShutdownKeepsQueuedLegacyEntriesRunning`、`#t23...`、`#t24...`、`#t25...`、`#b07PartialShutdownKeepsRunningManagedRegistrationAndLegacyQueue` |
| T40 | `DownloadChannelContractTest#t26FullShutdownClosesAllThreeSubmissionEntrances`、`#t27AndT28FullShutdownCancelsQueuedManagedAndBothLegacyEntries`、`#b08...` |
| T41 | `DownloadChannelContractTest#t29FullShutdownInterruptsRunningLegacyCleanupOnceForBothEntries`、`#t33RepeatedShutdownIsIdempotentAcrossChannels`、`#t33bRepeatedShutdownDuringRunningManagedCleanupInterruptsOnce`：清理阶段额外有效中断为 0 |
| T42 | `LegacyDownloadChannelTest#completedLegacyFailureIsRemovedBeforeErrorTranslation`：完成旧任务先注销再进行错误翻译 |
| T43 | `LegacyDownloadChannelTest#shutdownSnapshotDoesNotInterruptCompletedLegacyFailureTranslation`：关闭快照迟到时不再物理中断已完成业务 |
| T44 | `DownloadChannelContractTest#t30ToT32FullShutdownSuppressesPendingFxDeliveryAndKeepsTerminalState`、`LegacyDownloadChannelTest#legacySuccessQueuedOnFxIsSuppressedAfterShutdown`、`#legacyFailureQueuedOnFxIsSuppressedAfterShutdown` |
| T45 | `DownloadChannelContractTest#t25PartialShutdownSuppressesManagedFxDeliveryButKeepsLegacyCallbacks`、`LegacyDownloadChannelTest#managedOnlyShutdownDoesNotSuppressLegacyCallbacks` |
| T46 | `DownloadChannelContractTest#t35UnexpectedExecutorRejectionReturnsCancelledLegacyHandles`、`#t36AndT37SynchronousSubmissionFailuresPreserveObjectAndAllowRecovery`、`#b10UnexpectedExecutorRejectionClearsRegistrationsAndAllowsRecovery`、`ManagedDownloadExecutionTest#unexpectedExecutorRejectionFailsQueuedTask` |
| T47 | `DownloadChannelContractTest#b15IndependentServicesKeepIndependentDownloadState` |
| T48 | `DirectoryScanSchedulingTest#directoryScanCompletesWhileDownloadQueueIsBlocked`：下载队列阻塞时目录扫描先完成 |
| T49 | `LegacyContentApiTest#t01LegacyDownloadModPublishesFileWithoutVisibleTask`、`#t02LegacyDownloadContentModPublishesFileWithoutVisibleTask`、`#t11NullCallbacksDoNotThrowOrRegisterVisibleTask` |
| T50 | `ManageInstancesModUpdateTest#c27ClosedUpdatePageDoesNotCancelAndOtherPageEnablesSharedMod`、`#mainShutdownClearsManagedIndexAndCompletedUpdateWritesRealFile`、`ManagedModUpdateTest#disposeModUpdatesIsIdempotentAndDoesNotCancelWorker`、`DownloadTaskIntegrationTest#queuedProgressPageDisposalDoesNotCancelManagedTask`；应用关闭走 `MainViewModel.shutdown -> FrontendServices.shutdown`，页面 `dispose` 只释放页面观察关系、不取消真实任务 |

### 19.5 A07 实际验证统计

- `ArchitectureBoundaryTest`：21 tests / 0 failures / 0 errors / 0 skipped。
- 后端关联三类：74 tests / 74 passed / 0 skipped。
- 前端关联十四类：241 tests / 241 passed / 0 skipped。
- 核心七类连续三轮：每轮 7 suites、133 tests、133 passed、0 failures / 0 errors / 0 skipped；三轮共 399 项。
- 最终全量：`CAMLBackend` 2596（2529 passed、67 skipped）、`CAMLFront` 659、`CAMLLanguage` 4、`CAMLUI` 1；
  合计 274 suites、3260 tests、3193 passed、0 failures、0 errors、67 skipped。无 UP-TO-DATE/缓存计数冒充本轮结果。

## 20. 剩余风险及 B01 交接（2027-01-01）

- `ModDirectoryLock` 当前治理范围是同 JVM、规范化绝对 `modsDirectory` 的提交阶段互斥：网络阶段释放目录锁，
  多 Backend 共享同一把进程内锁；不保证跨进程互斥。实例锁与目录锁的固定顺序为
  `InstanceInstallLock -> ModDirectoryLock -> SharedLibraryTransaction -> PendingOptiFineMod`，不得反向获取。
- 路径别名、符号链接、挂载点、大小写不敏感语义和 `fileKey` 不可用平台仍存在能力限制；既有 67 项平台假设
  跳过覆盖 `ModDownloadTransactionTest` 49、`ModToggleTransactionTest` 16、`ModStateMigrationCollectorTest` 2。
  文件属性验证到实际 `rename`/`delete`/`createOnly` 系统调用之间仍存在 TOCTOU 窗口；硬链接能力随平台不同。
- `PendingOptiFineMod` 的共享发布、失败回滚责任，以及共享 API 文件的写入顺序与外来文件保护仍需在真实文件
  竞争和平台矩阵中持续核验；Windows/macOS 原生文件行为、符号链接/挂载点别名与跨进程互斥尚未完整验证。
- 既有 R7 已治理同 JVM 的 Mod 下载、启停、更新与 OptiFine NONE 共享目录提交阶段；不得将它描述为“完全未治理”，
  也不得声称所有文件替换竞争已解决。B01 风险审计入口：`design/mod-resource-lock-audit.md`、本节、以及
  `ModResourceLockIntegrationTest`、`SharedModDirectoryConcurrencyTest`、`OptiFineSharedModConcurrencyTest`、
  `ManageInstancesModUpdateTest` 的隔离与竞态证据。本轮不启动 B01 生产修复。

## 21. A07-R1 执行器规则与审计修正（2027-01-01）

> 审计基线：`9f3b2318da25511002c3dce062d7d55288492196`（PR #414）。本轮只改测试与设计文档，生产代码零修改；
> 实现提交 SHA 待审核后生成。

### 21.1 R1：字段级执行器访问规则

- 原 A07 规则禁止 `DownloadChannel` 之外所有前端类调用 `ExecutorService.execute`。隔离变异确认其既误报合法
  `FrontendServices.checkExecutor.execute`，又漏检 `downloadExecutor.submit`、先赋给 `Executor`/`ExecutorService`
  再提交等旁路；因此删除该全前端方法名禁令，改为 `JavaFieldAccess` 字段级规则。
- 受保护字段及合法来源矩阵：

  | 目标字段 | 允许来源 | 访问类型 | 说明 |
  |---|---|---|---|
  | `FrontendServices.downloadExecutor` | `FrontendServices.<init>` | `GET` / `SET` | 构造器初始化并传给 `DownloadChannel` |
  | `FrontendServices.downloadExecutor` | `FrontendServices.shutdownDownloadChannel` | `GET` | 关闭下载执行器（try/finally 产生两次只读访问） |
  | `DownloadChannel.executor` | `DownloadChannel.<init>` | `SET` | 保存注入的唯一执行器 |
  | `DownloadChannel.executor` | `DownloadChannel.submit` | `GET` | 唯一物理 `executor.execute(entry.futureTask())` |

  其他方法、其他所属类、非授权写入及返回/转交均被拒绝。生产扫描断言字段真实存在、合法来源集合精确匹配且
  违规数为 0；实际 JDK 25 字节码为 6 条合法访问（不硬编码总次数）。夹具通过同一规则工厂传入独立测试 owner，
  覆盖 T01–T18；T19 为生产零违规，T20 为受保护字段存在且合法访问非空。
- 唯一物理提交：断言 `DownloadChannel.submit` 存在；`DownloadChannel` 内 `ExecutorService/Executor.execute`
  调用来源集合精确为 `["submit"]`；不调用 `executor.submit` 再次包装；且 `DownloadChannel` 不依赖
  `Executors`/`ThreadPoolExecutor`/`ScheduledThreadPoolExecutor`/`ForkJoinPool`。`checkExecutor`、
  `metadataExecutor`、`directoryScanExecutor` 与自定义 `execute` 不受下载专属规则影响。
- 防恢复：断言生产导入不包含 `FrontendServices$LegacyDownloadRun`；在 `FrontendServices`、`DownloadChannel`、
  `LegacyDownloadAdapter` 及其嵌套类型范围断言不恢复 `attachFuture` 方法或 `futureCancelRequested` 字段。
  `DownloadTaskRunner.start`/`$Start` 的既有精确断言保留；无关测试夹具同名成员合法，不全局禁止。
- 静态能力边界：字段规则限制当前两个受保护字段的直接访问来源和 `DownloadChannel` 的显式提交调用点，不做全程序
  别名/间接数据流分析；FIFO、单线程峰值、取消与关闭时间线仍由注入执行器与行为测试验证。

### 21.2 R1 隔离变异结果

- 修复前（原 A07 规则，21 项测试）：M01 正常生产通过；M02 `checkExecutor.execute` 误报失败；
  M03 `downloadExecutor.execute` 失败（命中）；M04 `downloadExecutor.submit`、M05 `Executor` 别名执行、
  M06 `ExecutorService` 别名提交均错误通过；M07 恢复后通过。
- 修复后（25 项测试）：M01/M02/M07 通过；M03–M06 均因 `FrontendServices.downloadExecutor` 未授权 `GET`
  失败并报告来源方法/位置；M08 `DownloadChannel` 非 `submit` 方法 `execute` 同时触发字段访问与唯一提交断言；
  M09 非 `submit` 方法 `submit` 触发字段访问与禁止二次包装断言；M10 `directoryScanExecutor.execute` 合法通过；
  M11 在 `DownloadChannel.submit` 增加第二处 `execute` 触发来源集合 `["submit", "submit"]` 断言；M12 恢复通过；
  M13 恢复 `LegacyDownloadRun`、M14 恢复 `attachFuture`、M15 恢复 `futureCancelRequested` 均被防恢复断言拒绝；
  M16 无关测试夹具同名成员无违规；M17 恢复干净源码后 25/25 通过。全部变异仅在仓库外副本执行且编译成功。

### 21.3 R2 审计文档事实修正

- D01：`BackendDownloads.downloadContent` 修正为 6/7 参数旧重载（6 参内部新建令牌、7 参调用方令牌并在入口
  捕获快照）+ 8 参数显式快照重载；`ContentDownloadViewModel.downloadContentNow` 调用 8 参重载。
- D02：`DownloadsViewModel.startContentInstall`（String 实例名）记录为正式页面直接调用 0、兼容转发调用 1
  （`ContentDetailViewModel.install -> DownloadsViewModel.startContentInstall`），不再误写为无任何生产调用者。
- D03：`DownloadTaskRunner.Work<T>` 记录为 4 个生产 lambda 表达式（`ContentDownloadViewModel` 3：
  安装分支 2 + Mod 更新 1；`VersionInstallViewModel` 1），分布在 2 个生产类；`startManaged` 调用点 3 处。
- D04：按 A07-R1 实际新增断言更新 `LegacyDownloadRun`/`attachFuture`/`futureCancelRequested` 的防恢复范围，
  不声称未实现的全局保障。
- D05：T15–T19 为违规夹具；T20 为无关类同名方法合法夹具；T21–T32 为其余合法夹具。
- D06：T37 的旧运行取消清理期 `activeLegacyDownloadCount() == 0` 证据改为
  `DownloadChannelContractTest#t09LegacyRunningCancellationBlocksSuccessorUntilCleanupExits` ->
  `assertLegacyRunningCancellation`（`DownloadChannelContractTest.java:2279`）；`t40` 保留为取消/关闭竞争
  单次有效中断证据。
- D07：复核 `BackendDownloads.downloadMod`（5/6 旧 + 7 显式快照）、`installModpack`（5 旧 + 6 显式快照）、
  `installInstance`（3/4 旧 + 5 显式快照）、13 个旧安装重载、`BackendInstances.updateInstanceMod` 旧/显式重载、
  `ContentDownloadViewModel.downloadMod`/`downloadContent` 路径与
  `ContentDownloadViewModel.startContentInstallAtTarget` 调用数；同步修正 `DownloadChannel.execute` 为
  `DownloadChannel.submit -> executor.execute` 以及 `ContentDownloadViewModel.startContentInstallAtTarget`
  的 2 处调用（1 正式转发、1 类内兼容转换）。

### 21.4 A07-R1 验证统计

- `ArchitectureBoundaryTest`：25 tests / 25 passed / 0 skipped；额外连续三轮均 25/25。
- 前端关联回归 11 类：196 tests / 196 passed / 0 skipped。
- 最终全量：CAMLBackend 2596（2529 passed、67 skipped）、CAMLFront 663、CAMLLanguage 4、CAMLUI 1；
  合计 274 suites、3264 tests、3197 passed、0 failures、0 errors、67 skipped。67 项均沿用既有平台假设跳过
  （`ModDownloadTransactionTest` 49、`ModToggleTransactionTest` 16、`ModStateMigrationCollectorTest` 2）。
