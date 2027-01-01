# 共享 Mod 文件写入、OptiFine 回滚与 Loader API 发布审计（CAMLdebt B01）

> 审计日期：2027-01-01
> 审计基线：`0cff1fb2b39ca90a1660881668c7f94ebb0c19f7`（PR #415）
> B01-R1 修订日期：2027-01-01
> B01-R1 基线：`5b04ac27829ed867eace98e60fb7828e9e69417a`（PR #416）
> 范围：只读源码审计、仓库外隔离实验与设计建议。正式仓库生产代码零修改；不启动 B02a、B02b、B03、B04 或 P0-4.3。
> 风险分类：`[已实测复现]`、`[已有测试证明]`、`[源码静态推断]`、`[尚未验证]`、`[拟议行为]`。

## 1. 审计基线与范围

- 实际分支 `namelessgod2008`，起点工作区干净；`DownloadChannel`、`LegacyDownloadAdapter`、`ModDirectoryLock`、
  `ModDownloadTransaction`、`ModToggleTransaction`、`ModUpdateTransaction`、
  `PendingOptiFineMod.acquirePublicationLock`、`ArchitectureBoundaryTest` 下载执行器字段规则、
  `design/mod-resource-lock-audit.md` 与 `design/download-compatibility-audit.md` 第 21 节均存在。
- 环境：Linux x86_64、JDK 25.0.5.1、仓库 Gradle Wrapper。正式仓库仅新增本文件；隔离实验在
  `git archive HEAD` 创建的仓库外副本完成，基线 SHA 同为 `0cff1fb2b39ca90a1660881668c7f94ebb0c19f7`。
- 隔离副本：`/tmp/caml-b01.abDEXU`；实验报告证据：`/tmp/b01-evidence/`（含 E01/E02/E03 文本与 XML）。
  实验结束后临时副本已清理，证据摘要保留在 `/tmp/b01-evidence/`；临时测试代码不进入正式仓库。
- 本审计不修改锁、线程、执行器、配置格式、生产 API 或正式测试；所有“建议/目标行为”均标为 `[拟议行为]`。
- B01-R1 修订：以 `5b04ac27829ed867eace98e60fb7828e9e69417a` 为基线，重新核对
  `ProfileLoaderInstaller`、`VersionDirectoryStage`、`SharedLibraryTransaction` 与 `AtomicFiles`；在仓库外独立副本
  `/tmp/caml-b01r1.eFtY2C` 增加临时观测与符号链接实验（副本已删除），证据保留在 `/tmp/b01r1-evidence/`；
  正式仓库仅修改本文件。B01-R1 实验编号 T01–T10 与第 15 节 OptiFine 决策矩阵 T01–T20 相互独立。

## 2. 全仓共享 Mod 写入者清单

检索范围：`CAMLBackend/src/main/java` 中对 `mods`、`ModDirectoryLock`、`AtomicFiles`、`DurableFiles`、`Files`、
`VersionDirectoryStage`、`SharedLibraryTransaction`、`PendingOptiFineMod` 的调用，并逐条回溯调用者。
没有写入 `gameDirectory/mods` 或 `versions/<instance>/mods` 的生产代码只有下列路径；`InstanceInspector`、
`ModStateDiskObserver`、`ModStateMigrationCollector` 为只读观察，`ModpackLayout` 写入实例根标记文件而非 `mods`。

### 2.1 写入路径主表

| 路径与分类 | 调用入口、调用链与源码 | 实际写入目录与隔离模式 | 临时文件与正式目标 | 已有目标、内容与身份检查 | 是否可能替换已有文件及锁范围 | 取消、提交边界与失败清理责任 | 剩余风险 |
|---|---|---|---|---|---|---|---|
| 普通 MOD 下载 `[正式生产；公共兼容入口]` | `BackendDownloads.downloadMod` / `downloadContent(MOD)` → `ModService.downloadInternal`（`ModService.java:174`）→ `InstanceInstallLock`（`:194`）→ `ModDownloadTransaction.execute`（`ModDownloadTransaction.java:145`） | `NONE`：`gameDirectory/mods`；`FULL`：`gameDirectory/versions/<instance>/mods`（`GameDataLayout.java:21`、`:47`） | 预检/下载 staging：`mods/.caml-mod-download-*`、`download.jar`、目录标记、`target-identity`/`target-identity-aux-*`、`download-identity-*`；正式目标：`mods/<fileName>`（`:248`、`:310`、`:704`） | `inspectTarget`（`:342`）拒绝目录、符号链接、禁用变体、大小写别名；同哈希缓存命中直接复用（`:460`）；提交前复核目标大小/内容/身份（`:480`、`:536`、`:555`）；staged 文件及目录身份复核（`:618`、`:624`） | 已存在且内容变化时，在确认旧目标未变化后可用 `AtomicFiles.replace` 替换（`:227`）；目标原本不存在用 `createOnly`（`:225`）。`InstanceInstallLock` 覆盖整个方法；`ModDirectoryLock` 在预检（`:184`）和提交（`:212`）两段持有，网络下载阶段释放 | 取消检查在 `:175`、`:185`、`:205`、`:208`、`:211`、`:213`、`:223`；提交边界为目录锁内 `:224-229`；失败由外层 `finally` `cleanupStaging`（`:967`）按暂存目录/文件所有权清理，已发布后的清理失败保守保留（`:1064`） | 最终身份复核与 `Files.move`/`replace` 之间仍有 TOCTOU `[源码静态推断]`；fileKey 不可用时依赖硬链接身份凭据，硬链接不可用平台的能力边界 `[尚未验证]` |
| 实例 MOD 更新 `[正式生产]` | `BackendInstances.updateInstanceMod`（`BackendInstances.java:370`、`:391`）→ `InstanceInstallLock`（`:382`/`:407`）→ `updateInstanceModLocked`（`:415`）→ `ModUpdateTransaction.execute`（`ModUpdateTransaction.java:72`） | 按实例有效隔离模式得到实际 `mods`（`BackendInstances.java:421`） | staging：`mods/.caml-mod-update-*`、`download.jar`、`backup/`、`download.identity`（无 fileKey 时 `ModUpdateTransaction.java:100`、`:317`、`:346`）；正式目标：旧源、新目标（启用/禁用变体） | 唯一源候选、无损文件名、目标冲突、源身份/大小/SHA-256（`:251-271`、`:273-315`）；旧源备份并校验（`:317-331`）；发布前后身份/内容复核（`:333-344`、`:393-434`） | 同路径更新用 `AtomicFiles.replace`（`:130`）；异名更新先 `createOnly` 新目标（`:134`），确认后删除旧源（`:137`）；`persist.write`（`:140`）提交配置；整个提交/回滚在 `ModDirectoryLock`（`:106`）内，下载阶段释放（`:100` 前后），外层 `InstanceInstallLock` 全程持有 | 取消检查在 `:98`、`:105`、`:107`、`:117`、`:120`、`:124`，发布后不再响应取消；失败在锁内 `rollbackModUpdate`（`:436`），不完整回滚设置 `cleanupStaging=false`（`:142`）保留 staging 供人工恢复 | 已发布目标与系统调用的最终 TOCTOU `[源码静态推断]`；回滚冲突/不完整回滚留下 staging 与恢复资料，当前不自动回收 `[已有测试证明]`（`ModUpdateTransactionTest#t13`、`#t14`、`#t20`、`#t22`、`#t23`） |
| 实例 MOD 启停 `[正式生产]` | `BackendInstances.setModDisabled`（`BackendInstances.java:218`、`:232`）→ `setModDisabledLocked`（`:247`）→ 要求已持有 `InstanceInstallLock`（`:89-91`）→ `ModToggleTransaction.execute`（`ModToggleTransaction.java:73`） | 实际 `mods` 目录；NONE/FULL 由调用方解析（`BackendInstances.java:226`、`:242`） | 需要身份凭据时在 `mods` 写 `.caml-mod-toggle-identity-*`、`.caml-mod-toggle-anchor-*.identity`（`ModToggleTransaction.java:43-45`、`:310-402`）；正式对象：`<base>.jar` ↔ `<base>.jar.disabled` | 唯一候选（`:201-249`）、普通文件拒绝符号链接（`:297-308`）、fileKey/硬链接凭据/只读通道（`:310-365`）、移动前状态和身份复核（`:485-512`）、移动后身份确认（`:524-547`）、回滚前再次复核（`:549-610`） | 仅 `AtomicFiles.createOnly` 无覆盖改名（`:118`），不替换已存在目标；`ModDirectoryLock` 覆盖整个候选解析、移动、配置提交与回滚（`:95`）；实例锁由调用方持有；配置写入落在最内层 `SettingsStore.writeLock` | 无下载取消令牌；等待目录锁时仅支持物理中断。移动/配置失败在 `:122-130` 调用 `rollbackMove`，凭据清理在 `:629-780`；清理失败保守保留身份链接 | 无 fileKey 且硬链接不可用时的身份能力边界 `[尚未验证]`；失败时可能保留恢复凭据而非删除 `[已有测试证明]`（`ModToggleTransactionTest#t106`、`#t107`、`#t108`）；跨进程别名仍无保证 `[源码静态推断]` |
| OptiFine Standalone `[正式生产]` | `OptiFineInstaller.installStandalone`（`OptiFineInstaller.java:210`/`:222`）→ `installStandaloneWithExecution`（`:235`）→ `executeInstallation`（`:268`）→ `installStandaloneInternal`（`:503`） | 共享 `libraries` 与 `versions/<instance>`；不写 `mods`（`PendingOptiFineMod.noop()`，`:583`） | 暂存库事务、版本 staging（`VersionDirectoryStage.create`）、临时 installer 目录；无共享 Mod 临时文件/正式目标 | 资源路径越界、库校验和版本目录提交由 `VersionInstaller`/`VersionDirectoryStage` 检查；没有共享 Mod 目标检查 | 不替换共享 Mod；`InstallationCoordinator.withInstallLocks` 持有实例锁与共享库事务（`OptiFineInstaller.java:290`）；`PendingOptiFineMod.noop` 不获取根 `mods` 锁 | `executeInstallation` 在 `action` 成功前使用 `SharedLibraryReadLease`（`:297`），`completeInstallation` 在库 materialize/commit 后提交版本；无共享 Mod 回滚责任 | 无共享 Mod 文件窗口；与共享库/版本目录的部分提交语义见第 5 节 `[源码静态推断]` |
| OptiFine Legacy Forge `[正式生产]` | `OptiFineInstaller.install` → `installWithExecution`（`OptiFineInstaller.java:182`）→ `installWithForge`（`:390`）→ `modernForge=false`（`:466`）→ `OptiFineForgeIntegration.installLegacyLibraries`（`OptiFineForgeIntegration.java:36`） | 共享 `libraries` 与 `versions/<instance>`；不写 `mods`（`PendingOptiFineMod.noop()`，`OptiFineInstaller.java:494-498`） | 暂存库/版本 staging；Legacy Forge 只合并库与 manifest `[源码静态推断]` | 通过共享库事务和版本 staging 检查；不检查也不创建共享 Mod | 不替换共享 Mod；实例锁 + 共享库事务；无根 `mods` 目录锁 | 取消检查由 `completeInstallation` 统一处理；失败回滚由共享库事务与版本 staging 负责 | 共享库与版本目录并非跨资源原子事务 `[已有测试证明]`（`OptiFineInstallerCommitTest`） |
| OptiFine Modern Forge FULL `[正式生产]` | `OptiFineInstaller.installWithForge`（`OptiFineInstaller.java:390-501`）→ `OptiFineForgeIntegration.prepareModernForgeMod`（`OptiFineForgeIntegration.java:53`）→ `effectiveIsolation == FULL`（`:68-70`） | `versions/<staging>/mods/<OptiFine jar>`，随后随版本 staging 提交到 `versions/<instance>/mods`；不写根 `mods` | 正式目标位于唯一版本 staging 的 `mods`；`AtomicFiles.copyReplacing`（`:73-74`）写入 staging | `VersionDirectoryStage` staging 是新建临时目录；`copyReplacing` 会替换 staging 内同名文件，但正常情况下 staging 为空；无根 mods 检查 | 可以替换 staging 内已有同名文件（若外部篡改 staging）`[源码静态推断]`；不获取根 `ModDirectoryLock`（`OptiFineSharedModConcurrencyTest#o05`） | 取消/共享库/版本提交由 `executeInstallation` 与 `completeInstallation` 统一处理；失败清理由版本 staging/共享库事务负责 | staging 受外部攻击或安装器异常输出时的替换窗口 `[尚未验证]`；无跨资源原子性 `[源码静态推断]` |
| OptiFine Modern Forge NONE `[正式生产]` | 同 Modern Forge；`effectiveIsolation == NONE` → `PendingOptiFineMod.prepare`（`OptiFineForgeIntegration.java:77-79`） | 根 `gameDirectory/mods/<OptiFine jar>`；临时文件在 `gameDirectory/.caml-optifine-mod-*.tmp`（`PendingOptiFineMod.java:43-44`、`:112-123`） | 临时文件在游戏根；正式目标根 `mods`；`publishIfNeeded` 用 `AtomicFiles.createOnly`（`:204-212`） | `publishUnderLock` 检查 `mods` 目录类型、其他 OptiFine 文件冲突、目标普通文件、同 SHA-256 复用（`:177-203`）；发布后检查普通文件、身份、SHA 和临时身份（`:214-253`）；`joinExistingTarget` 只复用字节一致目标（`:256-277`） | 不覆盖已有不同内容；已有同内容可复用；失败回滚只删除本任务创建且仍匹配的目标（`:315-330`）；实例锁 + `ModDirectoryLock`（`:154-160`、`OptiFineInstaller.java:361`）+ 共享库写锁 + Pending 条纹锁（`:138`/`:304`） | `completeInstallation` 在 `:355`、`:362`、`:365` 检查取消，最后 `:366` 发布；finally `pending.close`（`:381`）负责回滚/临时清理，之后释放目录锁；发布后库 commit 之前失败会回滚已发布 Mod，stage `isCommitted` 后失败会 `markCommitted` 保留 Mod（见第 5、7 节） | `matchesCreatedFile` 与 `fileDeleter.deleteIfExists` 之间最终窗口可删除外来替换对象 `[已实测复现]`（E01-B/C/D/E/F）；fileKey 不可用/硬链接缺失降级路径 `[尚未验证]` |
| Fabric API `[正式生产；公共兼容入口]` | `FabricInstaller.install`（`FabricInstaller.java:67-147`）→ `ProfileLoaderInstaller.install`（`ProfileLoaderInstaller.java:187-293`）→ `installLocked`（`:303`）；版本设置页 `LoaderSelectionMapper` 可传非空 API（`LoaderSelectionMapper.java:35-36`），公共兼容 `BackendDownloads.installFabricVersion`（`:455-470`）也可传 API | 根 `gameDirectory/mods/<api file>`（`ProfileLoaderInstaller.java:412-419`）；实例 `versions/<instance>/mods/<api file>`（`:393-398`）；普通无链接场景是两份独立普通文件、非硬链接（E02 sameFile=false）；根为外部同内容有效链接时复用链接并依赖外部文件（E02-I）；根为预置指向实例 API 的悬空链接时，版本提交后链接生效且 root/instance `sameFile=true`（E02-J） | 暂存版本目录 `.caml-version-install-*` 内 `mods/<api file>`；正式根目标由 `copyIfDifferent` 写入 | `downloadApi`（`:430-459`）校验文件名越界并交由下载层校验 SHA-1/大小；`copyIfDifferent`（`:157-164`）只检查 `Files.isRegularFile`（默认跟随链接）、大小和 `Files.mismatch`，不捕获 fileKey，不拒绝符号链接，不区分为同内容的硬链接/别名；目标为目录时抛出 `FileSystemException` | 根目标已有不同内容时 `AtomicFiles.copyReplacing` 覆盖（`ProfileLoaderInstaller.java:163`、`AtomicFiles.java:86-97`）`[已实测复现]`（E02-C/D）；普通同字节复用（E02-B）；外部同内容有效符号链接复用且不替换条目（E02-I）；有效/悬空符号链接内容不同或始终悬空时被替换为普通文件、外部目标不修改（E02-F/G）；预置悬空链接在版本提交后指向实例 API 并保留（E02-J）；目录失败时版本目录先提交再补偿删除（E02-E/T01）。无 `ModDirectoryLock`；直接安装由 `withInstallLocks` 持有实例锁和共享库事务（`:210`/`:244`），共享库写锁在 commit 后保持到事务关闭，间接覆盖 API 复制；不构成根 Mod 目录锁 | API 下载在 `:393-398`，库 commit 在 `:401-408`，`stage.commit` 在 `:409-410` 正式提交版本目录并把 `versionCommitted` 置 true，根 API 复制在 `:412-419`；复制失败时 `catch`（`:422-426`）调用 `deleteRecursively` 补偿删除版本目录（尽力而为，部分 IOException 被忽略），共享库已提交且不回滚，根 API 不发布且不回滚；共享库事务失败回滚责任在事务/调用方 | 覆盖已有用户文件 `[已实测复现]`（E02-C/D）；根目录失败后版本目录已提交并被补偿删除、共享库保留 `[已实测复现]`（E02-E/T01）；符号链接复用/替换/悬空转有效不满足 B03 非普通拒绝与独立文件身份目标 `[已实测复现]`（E02-F/G/I/J）；无直接 API 并发锁测试 `[尚未验证]`；根 API 不参与事务回滚 `[已实测复现]`（隔离 `LoaderSnapshotTest` 探针） |
| Quilt API `[正式生产；公共兼容入口]` | `QuiltInstaller.install`（`QuiltInstaller.java:67-147`）→ `ProfileLoaderInstaller`（同上）；`LoaderSelectionMapper.java:38-39` 可传非空 API，公共兼容 `BackendDownloads.installQuiltVersion`（`:567-582`）可传 API | 根 `gameDirectory/mods/quilted-fabric-api.jar`；实例 `versions/<instance>/mods/quilted-fabric-api.jar`；普通无链接场景为独立普通文件，非硬链接；外部同内容有效链接复用（E03-I）；预置悬空链接指向实例 API 时版本提交后 root/instance `sameFile=true`（E03-J） | 同 Fabric：暂存版本 `mods/quilted-fabric-api.jar`，根目标由 `copyIfDifferent` 写入 | 与 Fabric 共用 `ProfileLoaderInstaller` 检查逻辑；Quilt 自己的 API 文件名/下载端点由 `QuiltInstaller`/`QuiltApiVersion` 提供（`QuiltInstaller.java:92-147`） | 与 Fabric 相同：覆盖不同内容、复用普通或外部同内容链接、目录失败、链接替换、悬空链接转有效；无 `ModDirectoryLock`；锁和事务路径与 Fabric 相同 | 与 Fabric 相同（`:393-426`）：版本目录先提交，根复制失败后尽力补偿删除，共享库已提交且保留；不能仅凭共用父类推断 Quilt 已验证，E03 与 T02 单独实测 | E03-C/D 覆盖 `[已实测复现]`；E03-E/F/G 与 E03-I/J 单独实测 `[已实测复现]`；版本提交/补偿顺序由 T02 插桩确认 `[已实测复现]`；Quilt 根 API 无事务回滚 `[源码静态推断]`；无专门 Quilt API 并发测试 `[尚未验证]` |
| Modrinth 整合包 `[正式生产]` | `BackendDownloads.installModpack`（`BackendDownloads.java:339-354`）→ `ModpackInstaller.installInternal`（`ModpackInstaller.java:189-247`）→ `ModpackInstallRequestMapper.map`（`ModpackInstallRequestMapper.java:24-60`）→ `LoaderInstallDispatcher.installStaged`（`LoaderInstallDispatcher.java:75-102`）→ `ProfileLoaderInstaller`/`ExternalLoaderInstaller` | 暂存实例 `versions/.caml-modpack-stage-<uuid>`（`ModpackInstaller.java:207-208`），成功后由外层 `VersionDirectoryStage.commitDirectory`（`:240`）发布到 `versions/<instance>`；内容 `mods` 位于该暂存版本目录，最终随版本目录发布；不写根 `mods`（官方映射） | 临时 `.caml-modpack-*.mrpack`（`:206`，finally 删除 `:244-246`）；overrides/文件直接写入暂存版本目录；`finalizeStagedVersion` 在暂存目录内 `AtomicFiles.createOnly` 最终 JSON/jar（`:82-117`） | 外层实例名新建检查（`:210`）、`VersionDirectoryStage.adopt` 目标不存在（`VersionDirectoryStage.java:57`、`:186-196`）；`downloadResolvedFiles` 拒绝重复路径和已存在目标（`ModpackInstaller.java:501-504`）；overrides 由 `SafeArchiveExtractor.extractPrefixes` 做路径/重复/限额/取消检查（`SafeArchiveExtractor.java:36-50`、`:90-104`），但对 staging 已存在同名条目使用 `TRUNCATE_EXISTING`（`:99-104`）`[源码静态推断]` | `LoaderInstallDispatcher.installStaged` 要求调用方已持有实例锁和外层事务（`:88-101`），而非自行获取；`ModpackInstaller` 用 `InstallationCoordinator.withInstallLocks(gameDirectory, [instance, minecraft, stagedInstance])`（`:219-221`）持有实例锁和共享库事务；无 `ModDirectoryLock`。整合包目录为新建 staging，通常不替换既有实例 | 取消检查在 `:202`、`:211`、`:218`、`:230`、`:232`、`:237`、`:239`、`:259-276` 及 `SafeArchiveExtractor` 每项 `:79`；提交边界为 `libraryTransaction.commit`（`:238`）后 `stage.commitDirectory`（`:240`）；失败由外层 stage 清理与共享库事务回滚负责（`:243`、`VersionDirectoryStage.java:215-228`） | 官方 mapper 对 Fabric/Quilt 使用 `Optional.empty()`（`ModpackInstallRequestMapper.java:47-48`），正式整合包不会创建根 API；overrides 与下载目标冲突已有测试 `[已有测试证明]`（`ModpackInstallerTest#rejectsModpackFileThatConflictsWithOverride`、`#rejectsDuplicateOverridePaths`）；外部 installer 输出任意 `mods` 未在真实平台验证 `[尚未验证]` |
| CurseForge 整合包 `[正式生产]` | 同 Modrinth 的 `ModpackInstaller.installInternal`；`readArchive` 识别 `manifest.json`（`ModpackInstaller.java:305-327`），`downloadCurseForgeFiles`（`:418-490`） | 同 Modrinth：暂存版本 `versions/.caml-modpack-stage-*` 下 `mods`；不写根 `mods`（官方 API 空） | 临时 `.caml-modpack-*.mrpack`；overrides 解压到暂存目录；下载文件写入暂存目录 | 同 Modrinth；CurseForge 目录映射仅允许 `mods`/`shaders`/`resourcepacks`（`:119-127`），`SafePaths.resolveUnder` 防越界（`:476-483`）；下载完整性要求 SHA-1/MD5（`:472-474`） | 同 Modrinth；不获取 `ModDirectoryLock`；外层实例锁 + 共享库事务；不替换既有实例 | 同 Modrinth；`downloadResolvedFiles` 检查重复/已存在（`:501-504`）；失败清理同 `installInternal` 外层 stage/事务 | 同 Modrinth；官方 API 空；外部 installer 输出/非普通文件平台行为 `[尚未验证]` |
| 整合包 overrides `[正式生产]` | `ModpackInstaller.extractOverrides`（`ModpackInstaller.java:330-359`）→ `SafeArchiveExtractor.extractPrefixes`（`SafeArchiveExtractor.java:36-50`） | 解压到整合包暂存版本目录，潜在写入 `mods/`；不触碰根 `mods` | 直接写暂存目录条目，非正式目标；暂存目录属于新建实例 | 路径越界、重复 ZIP 条目、限额和取消检查；`extractedFiles` 只记录当前档案，未检查 staging 已有文件，写入使用 `CREATE/TRUNCATE_EXISTING`（`:99-104`）`[源码静态推断]`；后续下载目标若已存在会拒绝（`ModpackInstaller.java:501-504`） | 不会替换既有正式实例文件；只可能覆盖同一 staging 内先前生成的同名文件 `[源码静态推断]`；无 `ModDirectoryLock`（staging 唯一） | 取消检查在 `SafeArchiveExtractor.java:79`；失败由外层 `VersionDirectoryStage.close` 删除 staging；无单独回滚条目 | staging 被异常写入者预置同名文件时覆盖风险 `[尚未验证]`；下载冲突有测试 `[已有测试证明]` |
| 安装失败回滚 `[跨路径]` | 见各路径执行方法；关键点：`PendingOptiFineMod.close`（`PendingOptiFineMod.java:287`）、`ModDownloadTransaction.cleanupStaging`（`:967`）、`ModUpdateTransaction.rollbackModUpdate`（`:436`）、`ModToggleTransaction.rollbackMove`（`:549`）、`ProfileLoaderInstaller` catch（`:422`）、`VersionDirectoryStage.close`（`:215`） | 各路径实际目录；OptiFine 根 mods；API 根/实例 mods；更新/启停实际 mods；整合包仅 staging | 临时文件/备份/身份凭据/版本 staging | 回滚均尽量检查所有权/身份/内容；OptiFine 只删除 creator 且未 retained 且通过 `matchesCreatedFile` 的文件；ModUpdate/ModToggle 保留冲突恢复资料；ModDownload 按暂存所有权清理 | 仅所属事务目标可替换/删除；外部占用时保守保留并追加 suppressed；`close` 的 OptiFine 清理 IOException 只记日志，不向调用者重抛（`PendingOptiFineMod.java:335-352`） | 失败清理发生在目录锁内的路径（OptiFine/ModUpdate/ModToggle）与目录锁释放后的路径（ModDownload 外层 finally）并存；共享库回滚仅覆盖 `SharedLibraryTransaction` 自己登记的库，不覆盖已写的根 API | 最终删除窗口 `[已实测复现]`（E01）；根 API 失败残留 `[已实测复现]`/`[源码静态推断]`；OptiFine 删除失败后状态仍移除 `[已有测试证明]`（`failedRollbackRemovesState...`） |
| 取消清理 `[跨路径]` | `DownloadCancellationToken` 在 `ModDownloadTransaction`、`ModUpdateTransaction`、`OptiFineInstaller`、`ProfileLoaderInstaller`、`ModpackInstaller`、`SharedLibraryLock`/`ModDirectoryLock` 中传递；`ModToggleTransaction` 无令牌参数 | 各路径实际目录；OptiFine/加载器取消发生在下载或提交前 | 取消前清理临时/staging；取消后已提交文件保留 | 取消仅在明确检查点生效；进入发布/配置提交后的路径不等同于可回滚；ModToggle 仅物理中断等待目录锁 | 取消不撤销已成功发布的文件；ModDownload/Update 发布前拒绝，OptiFine 库 commit 后不再检查取消，API 复制无独立取消检查（`ProfileLoaderInstaller.java:412-419`） | 取消清理责任分别由 `cleanupStaging`、`rollbackModUpdate`、`PendingOptiFineMod.close`、`VersionDirectoryStage.close` 承担；取消令牌不等待 `InstanceInstallLock`（`ModResourceLockIntegrationTest#c41`） | 发布后取消的跨资源语义 `[已有测试证明]`（`OptiFineInstallerCommitTest#ignoresCancellationAfterSharedLibrariesAreCommitted`）；取消清理窗口/外部竞争 `[源码静态推断]` |
| 临时目录清理 `[跨路径]` | `.caml-mod-download-*`/`.caml-mod-update-*`/`.caml-optifine-mod-*.tmp`/`.caml-version-install-*`/`.caml-modpack-stage-*`/`.caml-atomic-*`/`.caml-library-*`/`.caml-*-install-*`；恢复入口 `VersionDirectoryStage.recover`（`:107-170`） | 各路径对应目录或游戏根 | 均由所有者/身份检查后清理；失败时保守保留并记录日志；`AtomicFiles`/`DurableFiles` 在 finally 删除临时文件，异常可覆盖主异常（`AtomicFiles.java:86-97`、`DurableFiles.java:46-59`） | 清理前检查暂存目录/文件身份、标记、硬链接或凭据；`VersionDirectoryStage.recover` 清理无 journal 的版本 staging，不能恢复任意 Mod staging | 失败清理不覆盖外来文件的设计目标；实际最终删除窗口仍可删除外来替换（E01）；恢复只覆盖版本 staging 与共享库 journal，不覆盖所有 `.caml-mod-update-*`/`.caml-mod-download-*` | 清理责任方：ModDownload 外层 finally；ModUpdate 回滚失败保留；OptiFine `close`；API/整合包版本 stage；共享库事务 `close`；测试覆盖 `[已有测试证明]` 但恢复范围有限 `[源码静态推断]` | 进程终止后遗留恢复资料/临时文件 `[尚未验证]`；无全局跨模块清理器 `[源码静态推断]` |

### 2.2 间接与未发现正式调用者的路径

- `ExternalLoaderInstaller.installIntoLocked`（`ExternalLoaderInstaller.java:463-588`）把外部安装器生成的版本目录通过
  `LoaderInstallFiles.moveVersionDirectory`（`LoaderInstallFiles.java:54`）移入 `VersionDirectoryStage`；若外部
  Forge/NeoForge installer 在版本目录输出 `mods`，该目录会随版本 staging 进入最终实例目录。当前真实
  Forge/NeoForge 安装路径没有观察到输出 `mods` 的正式证据 `[尚未验证]`，但代码层面是潜在版本 `mods` 写入者。
- `BackendDownloads.installFabricVersion` / `installQuiltVersion`（`BackendDownloads.java:455`、`:567`）是公共
  兼容入口；`LoaderSelectionMapper`（`LoaderSelectionMapper.java:18-45`）的正式版本设置页路径可以产生非空
  `FabricApiVersion`/`QuiltApiVersion`，因此 API 非空发布不是纯理论调用。`ModpackInstallRequestMapper` 是唯一
  正式整合包映射，它在 `:47-48` 固定使用 `Optional.empty()`，因此正式整合包不会携带 API。
- `LoaderInstallDispatcher.installStaged`（`LoaderInstallDispatcher.java:75-102`）是公共方法，外部调用方可构造
  带非空 API 的 `InstallRequest` 并传入外层事务；正式生产整合包路径不这样构造 `[源码静态推断]`。
- `InstanceInspector`、`ModStateDiskObserver`、`ModStateMigrationCollector`、`BackendInstances.inspectInstance` 只读
  Mod 目录，不列入写入者；`ModService.downloadWorld` 写 `saves`，`setResourcePackDisabled` 写 `resourcepacks`，
  `ModpackLayout` 写 `.caml-modpack.json`，均不写 `mods`（`ModService.java:279-305`、`BackendInstances.java:261-305`）。

## 3. Mod 目录与文件身份

### 3.1 目录与隔离

- `GameDataLayout.effectiveIsolation`（`GameDataLayout.java:21-27`）检测版本目录 `.caml-modpack.json`，整合包强制
  `FULL`；`resolve`（`:47-56`）将 `FULL` 指向版本目录、`NONE` 指向游戏根目录。`InstanceLayout`/`ModService.contentDirectory`
  最终得到 `NONE: <game>/mods`、`FULL: <game>/versions/<instance>/mods`（`ModService.java:307-319`）。
- `GameDataLayout`、`ModDirectoryLock.normalize`（`ModDirectoryLock.java:159-162`）和 `SafePaths`（`SafePaths.java:17-52`）
  均为词法规范化；它们不解析父目录符号链接、挂载点、大小写不敏感别名。`SafePaths` 只保证越界拒绝，不能把词法
  相同误当成物理相同 `[源码静态推断]`。
- `InstanceInstallLock` 以 `gameDirectory + instanceId` 的哈希建立进程内锁和
  `<game>/versions/.caml-locks/<hash>.lock` 文件锁（`InstanceInstallLock.java:23-101`）；它不是按实际 `mods` 目录
  建锁，两个 NONE 实例即使共享根 `mods` 也使用不同实例锁。
- `ModDirectoryLock` 以 `modsDirectory.toAbsolutePath().normalize()` 建立同 JVM 的引用计数公平锁
  （`ModDirectoryLock.java:34-125`、`:181-190`），没有文件锁，不是跨进程锁 `[源码静态推断]`。

### 3.2 各事务的文件身份与内容判断

| 实现 | 身份对象与凭据 | 内容校验 | 最终删除/替换前检查 | 能力边界 |
|---|---|---|---|---|
| `PendingOptiFineMod` | `FileIdentity(fileKey,size,creationTime,lastModifiedTime)`（`:416-457`）；临时文件 `sha256`（`:120`、`:227-239`）；`TargetState.createdIdentity`/`createdSha256`（`:459-466`） | 发布前/后 SHA-256；`matchesCreatedFile` 要求 `createdIdentity.matches`、`createdSha256.equals` 且再次 `matches`（`:355-366`） | `publishUnderLock`（`:177-254`）和 `close`（`:315-330`） | fileKey 为 null 时退化为 size+mtime/creationTime；最终检查后无隔离移动，存在删除窗口 `[已实测复现]`；身份未知时保守保留 `[已有测试证明]` |
| `ModDownloadTransaction` | `TargetSnapshot(fileKey,size,sha256,identityLink)`（`:59-90`）；`StagedFileIdentity`（`:99-106`）；硬链接 `target-identity`、`target-identity-aux-*`、`download-identity-*`（`:42-44`、`:704-757`） | `inspectTarget` / `verifySnapshotUnchanged` / `verifyFinalTargetIdentity`（`:342-458`、`:480-501`、`:536-553`）；staged 校验（`:503-534`） | 目标存在用 `AtomicFiles.replace`，不存在用 `createOnly`（`:224-228`）；发布前重复检查（`:212-228`） | 没有最终系统调用前的不可分割原子验证；fileKey 不可用时依赖硬链接及辅助凭据，平台硬链接不可用时能力受限 `[尚未验证]` |
| `ModUpdateTransaction` | `ModUpdateSource(fileKey,size,sha256,disabled)`（`:40-55`）；备份；`PublishedModFile(fileKey,size,sha256,identityLink)`（`:57-64`）；无 fileKey 时 `download.identity`（`:333-365`） | 源/备份/发布身份与 SHA-256；`verifyUpdateSourceUnchanged`（`:301-315`）；`requirePublishedFileOwnership`（`:412-434`） | 发布时 `AtomicFiles.replace`/`createOnly`（`:130`/`:134`），删除旧源（`:137`），失败回滚（`:436-497`） | 硬链接不可用走保守身份；最终 `AtomicFiles` 系统调用前仍可能外部替换 `[源码静态推断]`；回滚冲突保留 staging `[已有测试证明]` |
| `ModToggleTransaction` | `ModFileIdentity(fileKey,size,sha256,sourceChannel,identityLink,auxiliaryLink)`（`:146-158`）；无 fileKey 时 `.caml-mod-toggle-*` 双硬链接（`:367-402`） | 打开只读 `FileChannel`、SHA-256、移动前后属性/凭据复核（`:310-365`、`:485-547`、`:581-610`） | `AtomicFiles.createOnly` 无覆盖移动（`:118`），失败 `rollbackMove` 仅 `createOnly` 回旧源（`:549-570`） | 清理失败保守保留凭据；fileKey/硬链接不可用平台有既有条件跳过与隔离验证 `[尚未验证]` |
| `ProfileLoaderInstaller` API | 无 fileKey/身份凭据；`apiFile` 仅由下载层校验后作为普通路径传递（`:393-398`、`:430-459`） | `copyIfDifferent` 仅比较 `Files.isRegularFile`（默认跟随链接）、大小与 `Files.mismatch`（`:157-164`） | 根目标同内容普通文件直接返回；不同内容或 `isRegularFile` 为假时由 `AtomicFiles.copyReplacing` 替换（`:163`、`AtomicFiles.java:86-97`） | 不捕获根/实例文件身份；不同内容普通文件被覆盖 `[已实测复现]`（E02/E03 C/D）；外部同内容有效链接被跟随并保留复用，根依赖外部文件（E02-I/E03-I）；预置指向实例 API 的悬空链接在版本提交后生效并保留，root/instance `sameFile=true`（E02-J/E03-J）；不同内容有效链接与始终悬空链接被替换（E02-F/G/E03-F/G）`[已实测复现]` |

## 4. R7 已有保护范围

### 4.1 已治理事实

- R7 已将四条写入链路接入 `ModDirectoryLock`：
  - 普通 MOD 下载：`ModDownloadTransaction.execute` 预检锁（`:184`）与提交锁（`:212`）；
  - 实例 MOD 更新：`ModUpdateTransaction.execute` 预检锁（`:85`）与提交锁（`:106`）；
  - 实例 MOD 启停：`ModToggleTransaction.execute`（`:95`）；
  - OptiFine NONE 共享发布：`PendingOptiFineMod.acquirePublicationLock`（`:154-160`）在
    `OptiFineInstaller.completeInstallation`（`:361`）内获取。
- R7 固定锁顺序为 `InstanceInstallLock → ModDirectoryLock → SharedLibraryTransaction 写锁 →
  PendingOptiFineMod 条纹锁`（`OptiFineInstaller.java:356-360`、`InstallationCoordinator` 的实例锁完成后才建事务
  `InstallationCoordinator.java:143-155`；`PendingOptiFineMod.lockFor` `:368-372`）。`completeInstallation` 在已持有
  共享库写锁时拒绝反向获取目录锁（`:356-360`）。
- 共享库读写由 `SharedLibraryReadLease`（`SharedLibraryReadLease.java:20-40`）和
  `SharedLibraryTransaction.materialize/commit/close`（`SharedLibraryTransaction.java:253-342`）协调；`SharedLibraryLock`
  同时使用进程内公平读写锁和文件锁（`SharedLibraryLock.java:21-81`），而 `ModDirectoryLock` 只有同 JVM 互斥。
- 已有测试保护：`ModDirectoryLockTest`（20 项）、`SharedModDirectoryConcurrencyTest`（36 项，含 `s01`–`s36`）、
  `OptiFineSharedModConcurrencyTest`（30 项，含 `red01`–`red03`、`c17`–`c24`）、`OptiFineInstallerCommitTest`（7 项）、
  `PendingOptiFineModTest`（28 项）、`ModResourceLockIntegrationTest`（3 项）。这些测试证明同 JVM 下普通下载、
  更新、启停、OptiFine NONE 发布之间的主要交错已接入目录锁，不能描述为“R7 完全未治理” `[已有测试证明]`。

### 4.2 尚未覆盖或边界

- `ProfileLoaderInstaller` 的根 `gameDirectory/mods` API 写入不在 `ModDirectoryLock` 内，也没有根 API 的文件身份/
  内容增量保护；它是正式生产路径（版本设置页 `LoaderSelectionMapper` 非空 API）`[源码静态推断]`，E02/E03 已实测
  覆盖不同内容、目录、符号链接和悬空链接 `[已实测复现]`。
- `PendingOptiFineMod` 的回滚删除在 `matchesCreatedFile` 后到 `fileDeleter.deleteIfExists` 之间没有隔离或复核；
  R7 测试没有覆盖该最终窗口 `[已实测复现]`（E01）。
- `ModDirectoryLock` 不覆盖跨 JVM/跨进程；`InstanceInstallLock` 的文件锁按实例，不覆盖两个 NONE 实例共享同一
  `mods` 目录的跨进程互斥（`InstanceInstallLock.java:23-101`、`ModDirectoryLock.java:34-125`）`[尚未验证]`。
- `ExternalLoaderInstaller` 将外部 installer 输出的整个版本目录复制到 `VersionDirectoryStage`，可能间接带入
  `versions/<instance>/mods`；没有正式平台证据表明 Forge/NeoForge installer 当前会输出该目录 `[尚未验证]`。

## 5. OptiFine 完整事务顺序

### 5.1 从入口到提交

现代 Forge + OptiFine NONE 的实际顺序如下（括注为当前源码位置）：

1. `OptiFineInstaller.install` → `installWithExecution`（`OptiFineInstaller.java:182-208`）校验实例名、版本与参数，
   进入 `executeInstallation`（`:268-314`）。
2. `executeInstallation` 先检查 `token.throwIfCancelled()`（`:278`），再调用
   `InstallationCoordinator.withInstallLocks(gameDirectory, List.of(instanceId, gameVersion), ...)`（`:290-291`），
   持有两个排序后的 `InstanceInstallLock` 并建立当前线程的 `SharedLibraryTransaction`（`InstallationCoordinator.java:104-155`）；
   此时共享库事务尚未取得写锁。
3. 创建 `VersionDirectoryStage`（`OptiFineInstaller.java:293-294`），获取 `SharedLibraryReadLease`（`:297-298`），
   在该读租约内执行 `action.execute`（`:299-300`）：安装 Forge、基础版本、运行 installer，并在
   `installWithForge` 内按 `mainClass` 判断 Legacy/Modern（`:466-471`）；Modern NONE 调用
   `OptiFineForgeIntegration.prepareModernForgeMod`（`:53-80`）得到 `PendingOptiFineMod`：
   `prepare` 把源 jar 复制到 `gameDirectory/.caml-optifine-mod-*.tmp`，计算 SHA-256 并捕获临时文件身份
   （`PendingOptiFineMod.java:90-132`）；Modern FULL 则在版本 staging 的 `mods` 中 `copyReplacing`（`:70-75`）并返回
   `noop`。Legacy/Standalone 也返回 `noop`（`OptiFineInstaller.java:494-498`、`:583`）。
4. `action.execute` 返回 `InstallOutcome`，读租约关闭（`:297-301`）后立即调用 `completeInstallation`（`:303-306`）。
5. `completeInstallation`（`:343-388`）执行：
   1. `token.throwIfCancelled()`（`:355`）；
   2. 若 `pending.requiresSharedDirectoryLock()` 且 `libraryTransaction.holdsWriteLock()`，抛出反向锁顺序异常（`:356-360`）；
   3. `publicationLock = pending.acquirePublicationLock(token)`（`:361`；NONE 真实目标为 `ModDirectoryLock`，
      FULL/noop 返回 null；`PendingOptiFineMod.java:154-160`）；
   4. 再次 `token.throwIfCancelled()`（`:362`）；
   5. `libraryTransaction.materialize()`（`:363`；有暂存合并时在这里获取共享库写锁，`SharedLibraryTransaction.java:253-272`）；
   6. `ExternalLoaderInstaller.verifyInstalledLibraries("OptiFine", installed)`（`:364`）；
   7. 再次 `token.throwIfCancelled()`（`:365`）；
   8. `pending.publishIfNeeded()`（`:366`；在 `PendingOptiFineMod` 条纹锁内完成 `createOnly`/复用/冲突检查与发布后身份校验，
      `PendingOptiFineMod.java:134-148`、`:177-277`）；
   9. `libraryTransaction.commit()`（`:367`；`commit` 即使无 pending merge 也会 `ensureWriteLock`，`SharedLibraryTransaction.java:290-296`）；
   10. `afterLibraryCommit.run()`（`:368`；生产调用通常为空 lambda，测试通过该回调观察持锁窗口）；
   11. `stage.commit(installed)`（`:370`）；
   12. `pending.markCommitted()`（`:371`；若 `stage.commit` 抛异常但 `stage.isCommitted()` 为真，`catch` 中再次标记，`:373-377`）。
6. `finally` 先 `pending.close()`（`:381`），后 `publicationLock.close()`（`:383-385`）。`pending.close()` 在目录锁仍被持有时
   删除临时文件、按所有权回滚/保留目标并清理 `TARGET_STATES`（`PendingOptiFineMod.java:287-353`）。
7. `executeInstallation` 的 `finally` 再调用 `outcome.close()`（`:307-311`）；`InstallOutcome.close` 调用
   `pending.close()`（`:620-623`）但 `PendingOptiFineMod.closed` 已为 true，故幂等返回。
8. 离开 `withInstallLocks` 时 `try-with-resources` 关闭 `SharedLibraryTransaction`（`InstallationCoordinator.java:150-155`），
   仅此时释放共享库写锁（若已取得）；外层实例锁也在 `finally` 中逆序释放（`:159-168`）。

### 5.2 锁持有阶段

| 阶段 | 实例锁 | `ModDirectoryLock` | 共享库写锁 | Pending 条纹锁 |
|---|---|---|---|---|
| installer 下载、Forge/base 安装、生成 OptiFine 产物、`prepare` | 持有（`withInstallLocks`） | 不持有 | 不持有（仅读租约 `OptiFineInstaller.java:297`） | 不持有 |
| `completeInstallation` 获取 publicationLock 前 | 持有 | 不持有 | 不持有 | 不持有 |
| `pending.publishIfNeeded` | 持有 | NONE 持有；FULL/noop 不持有 | 通常已在 `materialize` 获取（无 pending merge 时至 `commit` 获取） | `publishIfNeeded` 内部持有目标目录条纹锁（`PendingOptiFineMod.java:138`） |
| `libraryTransaction.commit`、`afterLibraryCommit`、`stage.commit`、`pending.markCommitted` | 持有 | 同上 | 持有（`commit` 的 `ensureWriteLock`） | `markCommitted` 内部短暂持有条纹锁 |
| `pending.close` | 持有 | 同上 | 持有（直到事务关闭） | `close` 内部持有条纹锁（`PendingOptiFineMod.java:304`） |
| 释放 `publicationLock`、关闭共享库事务、释放实例锁 | 逐步释放 | 释放 | 释放 | 已释放 |

没有发现目录锁与共享库写锁的反向获取：`completeInstallation` 明确拒绝“已持有写锁后再取目录锁”（`OptiFineInstaller.java:356-360`），
而目录锁总是在 `materialize` 前获取。`SharedLibraryTransaction.ensureWriteLock` 也拒绝“持有读租约时取写锁”
（`SharedLibraryTransaction.java:348-350`），但读租约在 `completeInstallation` 前已关闭。上述锁序为当前实现事实；
不得在后续修复中通过新增反向获取规避最终删除窗口 `[拟议行为]`。

### 5.3 `stage.commit` 异常与 `stage.isCommitted()`

`VersionDirectoryStage.commit` 先调用 `commitDirectory()`（`VersionDirectoryStage.java:178-199`）：它把 staging
`AtomicFiles.createOnly` 移到最终版本目录，设置 `committed = true`，删除 journal 并返回目标路径；随后才调用
`installed.relocateVersionDirectory(target)`（`:180-183`）。后者会通过 `InstancePaths.versionJson` 对实例 ID 做校验，
因此在测试 `OptiFineInstallerCommitTest#versionDirectoryFailureAfterPublishKeepsCreatedSharedMod`（`:217-239`）中，
非法实例 ID `bad/name` 使 `commitDirectory()` 已经成功、`committed=true`，但 `relocateVersionDirectory` 抛
`RuntimeException`。`completeInstallation` 的 `catch` 检查 `stage.isCommitted()` 为 true 后调用
`pending.markCommitted()`（`OptiFineInstaller.java:373-377`），从而在 `finally pending.close()` 时把共享 Mod 标记为
`retained`，避免删除已经随版本目录发布的 OptiFine 文件，造成版本目录与共享 Mod 不一致 `[已有测试证明]`。

若失败发生在 `commitDirectory()` 之前（例如目标版本目录已存在，`OptiFineInstallerCommitTest#versionDirectoryFailureBeforePublish...`
`:189-214`），`stage.isCommitted()` 为 false，`pending.close()` 会在目录锁内按所有权删除已发布的共享 Mod；
但共享库 `SharedLibraryTransaction` 已在该失败点之前 commit，库变更不会回滚，说明共享库与版本/Mod 不是跨资源原子事务
`[已有测试证明]`/`[源码静态推断]`。

## 6. TargetState 与多参与者生命周期

### 6.1 状态字段与表

`PendingOptiFineMod` 的共享状态定义在 `PendingOptiFineMod.java:459-466`：

- `TARGET_STATES` 是静态 `ConcurrentHashMap<Path, TargetState>`（`:47`），键为规范化绝对目标路径；
- `DIRECTORY_LOCKS` 是 64 条静态 `ReentrantLock` 条纹锁（`:45-46`），按 `target.getParent()` 的哈希取模选择
  （`lockFor`，`:368-372`）；
- `TargetState.createdByTask` 只在 `publishUnderLock` 成功创建并完成临时身份校验时为 true（`:246-253`）；
  复用已有同字节目标或在目标出现竞态后加入时，`joinExistingTarget` 创建/加入的状态 `createdByTask=false`（`:256-277`）；
- `createdIdentity`/`createdSha256` 保存创建者发布时的身份与 SHA-256（`:247-249`），供最后一个参与者回滚时复核；
- `retained` 表示已有参与者提交成功或版本目录已提交，禁止任何参与者再删除共享目标；`markCommitted` 设置它
  （`:162-175`）；
- `active` 是 `IdentityHashMap` 管理的当前参与者集合，使用对象身份而非 `equals`（`:26`、`:464-465`）；
- `joinedState` 是当前 `PendingOptiFineMod` 实例加入的状态；`published` 表示本次实例已发布或加入目标；
  `completed` 表示本实例已提交。`TARGET_STATES` 在最后参与者关闭且 `active` 清空时移除（`:312-344`）。

### 6.2 加入、提交、回滚与旧代次

- 发布前在条纹锁内检查 `mods` 目录不是普通文件、不是其他活跃 OptiFine 版本文件、目标若存在必须是普通文件且
  SHA-256 相同；不存在时用 `AtomicFiles.createOnly` 发布，随后捕获身份/校验内容/校验临时身份（`:177-254`）。
- `joinExistingTarget` 若发现已有状态由创建者建立，会先验证 `createdIdentity.matches(target)`；失败（包括读取身份失败）
  则丢弃旧状态并在 `TARGET_STATES` 放入新的非创建者状态（`:256-277`）。因此旧代次任务保留的 `joinedState` 不再等于
  `TARGET_STATES.get(target)`。
- 每个参与者在 `close` 中先从 `active` 移除自己；只有最后一个参与者、且 `participant && current && !retained &&
  createdByTask` 时，才调用 `matchesCreatedFile` 并可能删除目标（`:301-334`）。任一参与者 `markCommitted` 或 `close`
  时 `completed` 为 true 都会设置 `retained=true`（`:309-311`、`:162-175`），使所有参与者保留目标。
- 旧代次退出不能删除新代次文件的两个保护：其一是 `current = TARGET_STATES.get(target) == state`，新代次替换表项后
  旧状态不满足 `current`；其二是 `matchesCreatedFile` 同时核对 `createdIdentity` 与 `createdSha256`（`:355-366`），
  即使仍在同一目标，新内容/新身份也不匹配。既有测试覆盖：
  `oldTaskCommitDoesNotProtectNewFileAtSamePath`、`oldTaskCloseDoesNotRemoveNewFileAtSamePath`、
  `creatorCommitAfterReuserFailureKeepsSharedTarget`、`reuserCommitPreventsCreatorRollbackFromDeletingSharedTarget`、
  `bothFailuresRemoveTargetAfterCreatorClosesFirst`、`bothFailuresRemoveTargetAfterReuserClosesFirst`（`PendingOptiFineModTest.java:350-445`）
  `[已有测试证明]`。
- 边界：fileKey 不存在时 `FileIdentity` 使用 size/mtime/creationTime 组合，若平台同时无法提供稳定身份且外部替换恰好复用
  全部可观察属性，旧代次识别能力下降 `[尚未验证]`；`close` 在最后一个参与者关闭后无条件从 `TARGET_STATES` 移除状态，
  即使 `fileDeleter.deleteIfExists` 抛 IOException，也会留下目标文件但失去状态追踪（`:335-345`），既有
  `failedRollbackRemovesStateSoFutureReuseCannotDeleteFile` 证明状态被移除 `[已有测试证明]`。

## 7. OptiFine 最终删除窗口

`PendingOptiFineMod.close` 在最后一个参与者、非 retained、创建者场景中先执行：

```java
boolean matched;
try {
    matched = matchesCreatedFile(state); // (1) 身份、SHA-256、再次身份检查
} catch (IOException e) {
    matched = false; // 保守保留
}
if (matched) {
    fileDeleter.deleteIfExists(target); // (2) 实际删除系统调用
    DurableFiles.forceDirectory(target.getParent());
}
```

对应源码为 `PendingOptiFineMod.java:315-330`。`matchesCreatedFile` 内部先检查 `createdIdentity.matches(target)`、
`createdSha256.equals(sha256(target))`，最后再次 `createdIdentity.matches(target)`（`:355-366`）。因此身份检查完成到
`fileDeleter.deleteIfExists` 执行之间存在一个没有目录锁/身份再复核的系统调用窗口；`ModDirectoryLock` 只与协作的
Launcher 写入者互斥，不能阻止外部进程或已经绕过锁的写入者在该窗口替换目标。

本窗口的安全契约应当是“只删除当前事务创建且删除瞬间仍属于该事务的对象”；当前 `Files.deleteIfExists` 只按路径删除，
不验证路径当前指向的对象是否为刚复核的对象 `[已实测复现]`（E01-B/C/D/E/F）。修复方向必须把对象先移入私有隔离位置并在
隔离位置复核/删除，或采用等价的可证明原子身份方案；仅在删除前增加一次更多属性检查仍不能消除该窗口 `[拟议行为]`。

## 8. E01 实验记录

### 8.1 实验环境与方法

- 仓库外副本：`/tmp/caml-b01.abDEXU`（`git archive HEAD`，基线 `0cff1fb2b39ca90a1660881668c7f94ebb0c19f7`）。
- 临时测试位于副本 `CAMLBackend/src/test/java/org/chs/camlauncher/backend/loader/optifine/PendingOptiFineModTest.java`，
  方法 `auditE01FinalDeletionWindow`；复用 `prepare(source, game, target, FileIdentity::capture, fileDeleter)`。
- 首次 `FileDeleter` 处理正式目标时通过两个 `CountDownLatch` 暂停；主线程把当前正式目标移动到 `saved-*.jar`，在原位置
  放入外来对象，然后释放 `FileDeleter` 执行真实的 `Files.deleteIfExists(file)`。`matchesCreatedFile` 未被修改。
- 符号链接能力独立探测：在本机 Linux 上 `probeSymbolicLinkSupport` 成功创建链接；E01-E/F 正常执行，没有以
  “不支持符号链接”跳过普通文件场景。实验普通文件 E01-A–D 不受符号链接能力影响。
- 本次运行报告副本：`/tmp/b01-evidence/e01-results.txt`；XML：`/tmp/b01-evidence/e01-normal.xml`
  （1 test / 1 passed / 0 skipped / 0 failures / 0 errors）。

### 8.2 E01-A 至 E01-F 结果

所有场景 `FileDeleter` 调用次数均为 1，`TARGET_STATES` 均释放，临时文件残留均为 false，`close` 无异常/无 suppressed。
`savedKey` 为原发布目标移走后的身份；`foreignKey` 为替换对象创建后的身份；fileKey 为本次运行观测的 JDK 文件键字符串。

| 场景 | 替换对象 | publishedKey → savedKey | foreignKey | 目标最终状态/内容 | 保存原文件 | 外来对象/外部目标最终状态 | 结论 |
|---|---|---|---|---|---|---|---|
| E01-A | 不替换 | `(dev=2e,ino=765161)` → 不适用 | 不适用 | `ABSENT` | 不适用（正常回滚删除） | 不适用 | 正常回滚通过 `[已有测试证明]` |
| E01-B | 不同内容普通文件 | `(dev=2e,ino=765168)` → `(dev=2e,ino=765168)` | `(dev=2e,ino=765169)` | `ABSENT`；外来 `foreign-different-content` 被删除 | 存在，内容 `created-content` | 外来文件已不存在 | 最终窗口删除外来文件 `[已实测复现]` |
| E01-C | 同内容不同身份普通文件 | `(dev=2e,ino=765176)` → `(dev=2e,ino=765176)` | `(dev=2e,ino=765177)` | `ABSENT`；外来 `created-content` 被删除 | 存在，内容 `created-content` | 外来同内容文件已不存在 | 同字节不提供保护 `[已实测复现]` |
| E01-D | 空目录 | `(dev=2e,ino=765184)` → `(dev=2e,ino=765184)` | `(dev=2e,ino=765185)` | `ABSENT`；空目录被 `Files.deleteIfExists` 删除 | 存在，内容 `created-content` | 外来空目录已不存在 | 非普通对象也会被删除 `[已实测复现]` |
| E01-E | 指向外部临时文件的符号链接 | `(dev=2e,ino=765192)` → `(dev=2e,ino=765192)` | 链接 `(dev=2e,ino=765194)`；外部文件 `(dev=2e,ino=765193)` | 目标 `ABSENT`（链接被删除） | 存在，内容 `created-content` | 外部文件仍存在，内容 `external-symbolic-content`，身份不变 | 只删除链接，不删除外部目标 `[已实测复现]` |
| E01-F | 悬空符号链接 | `(dev=2e,ino=765201)` → `(dev=2e,ino=765201)` | 链接 `(dev=2e,ino=765202)` | 目标 `ABSENT`（链接被删除） | 存在，内容 `created-content` | 外部路径不存在 | 悬空链接也被删除，外部无目标可改 `[已实测复现]` |

E01 说明：原发布文件均被保存且内容保持 `created-content`；B/C/D 的外来对象被错误删除，E/F 删除的是链接条目而非外部目标。
这不是“实现已经保护外来文件”的证据，而是最终检查后替换窗口的确定性反例 `[已实测复现]`。

## 9. Fabric API 发布链路

- 正式调用入口：`BackendDownloads.installInstance`（`BackendDownloads.java:378-385`）→ `LoaderInstallDispatcher.dispatch`
  （`LoaderInstallDispatcher.java:104-159`）→ `FabricInstaller.install`（`FabricInstaller.java:67-147`）→
  `ProfileLoaderInstaller.install`（`ProfileLoaderInstaller.java:187-249`）→ `withInstallLocks`
  （`:210-215`、`:244-248`）→ `installLocked`（`:303-428`）。版本设置页通过
  `LoaderSelectionMapper.map` 把用户选择的 `FabricApiVersion` 放入 `LoaderSpec.Fabric` 的 `Optional`（`LoaderSelectionMapper.java:35-36`），
  因此正式桌面路径可以携带非空 API；`BackendDownloads.installFabricVersion`（`:455-470`）是公共兼容入口。
- 在 `installLocked` 中，`stage = VersionDirectoryStage.create`（`:365-366`），获取 `SharedLibraryReadLease`（`:369-370`）
  后执行 `versionInstaller.installProfileInto`（`:371-392`）；若 `apiVersion != null`，`downloadApi` 下载到
  `stage.directory()/mods/<filename>`（`:393-398`、`:430-459`），下载时校验文件名规范化、大小和哈希。
- `commitLibraryTransaction` 为 true 时（直接 `FabricInstaller` 路径），先 `materialize`、验证库、`token.throwIfCancelled`、
  `libraryTransaction.commit`（`:401-408`）；随后 `stage.commit` 正式发布版本目录（`:409-410`，内部将 `committed`
  置真），`versionCommitted` 在提交返回后置 true；最后从 `installed.versionDirectory()/mods/<file>` 复制到
  `gameDirectory/mods/<file>`（`:412-419`）。复制由 `copyIfDifferent`（`:157-164`）和 `AtomicFiles.copyReplacing`
  （`:86-97`）完成，不获取 `ModDirectoryLock`。
- 失败清理与提交状态须分开记录：根 API 复制失败时，版本目录已经提交（`stage.isCommitted()==true`、
  `versionCommitted==true`），`catch` 调用 `deleteRecursively(targetVersionDirectory)`（`:422-426`）执行补偿删除；
  该删除是尽力而为，`ProfileLoaderInstaller.deleteRecursively`（`:166-181`）忽略逐路径及遍历 IOException，
  本机正常权限下版本目录被删除，但不能承诺所有平台上一定删除成功。共享库在根复制前已经 `commit`，不回滚且保留；
  根 API 文件不是共享库事务成员，回滚不由该 catch 负责。T01 插桩观测和最终断言见 11.5、19.5。
- 发布顺序的安全问题：`copyIfDifferent` 对“`Files.isRegularFile(target)` 为真、同大小且 `Files.mismatch == -1`”
  直接返回；否则调用 `AtomicFiles.copyReplacing`。`Files.isRegularFile(target)` 未传 `NOFOLLOW_LINKS`，默认跟随
  符号链接：根为外部同内容有效链接时直接返回并保留链接，根依赖外部文件（E02-I）；根预置指向实例 API 的悬空链接时，
  版本提交后链接生效，检查通过并保留链接，root/instance `sameFile=true`（E02-J）；不同内容有效链接和始终悬空链接
  则被替换为普通文件，外部目标不变（E02-F/G）。实现没有 fileKey/身份凭据，也没有 `ModDirectoryLock`，不拒绝目录
  以外的非普通对象或同内容符号链接。
- 上述结论与 E02/E02-I/E02-J/T01 结果一致；`FabricInstallerTest` 的 4 项正式测试覆盖正常安装、API 下载失败回滚、
  显式快照和兼容重载，但没有覆盖已有外部根 API 文件、符号链接或根复制失败后的补偿删除语义 `[源码静态推断]`。

## 10. Quilt API 发布链路

- `QuiltInstaller.install`（`QuiltInstaller.java:67-147`）与 Fabric 一样委托 `ProfileLoaderInstaller`；`QuiltService`
  提供 loader profile，`QuiltApiVersion` 提供 API 文件名/URL/SHA-1/大小（`QuiltInstaller.java:92-147`）。
- 目标与 Fabric 同构：`stage.directory()/mods/quilted-fabric-api.jar` 下载（`ProfileLoaderInstaller.java:393-398`），
  `stage.commit` 提交版本目录后复制到 `gameDirectory/mods/quilted-fabric-api.jar`（`:412-419`）；`copyIfDifferent` 和
  `AtomicFiles.copyReplacing` 使用完全相同的无身份/无目录锁实现（`:157-164`）。版本提交后的补偿删除与 Fabric
  同构；T02 单独插桩确认 Quilt 的顺序，不沿用 Fabric 推断。
- `LoaderSelectionMapper` 的 Quilt 分支明确保留 `Optional.ofNullable(quiltApi)`（`LoaderSelectionMapper.java:38-39`），
  `BackendDownloads.installQuiltVersion`（`:567-582`）是公共兼容入口，因此 Quilt API 是正式生产路径而非仅测试路径。
- 不能以“Fabric 与 Quilt 共用父类”代替实测：E03 单独运行 Quilt 路径并单独记录结果；E03-C/D 覆盖已有不同内容文件
  `[已实测复现]`，E03-E 的目录失败由 T02 确认“版本已提交后补偿删除”，E03-F/G 与 E03-I/J 分别覆盖不同内容链接、
  始终悬空链接、外部同内容有效链接和“安装前悬空、版本提交后生效”的链接 `[已实测复现]`。

## 11. E02/E03 实验记录

### 11.1 实验环境与统计

- 隔离副本同 E01；在副本 `FabricInstallerTest` 增加 `auditE02NormalCases` 与
  `auditE02ExistingDifferentRootFilesShouldBePreserved`；在 `QuiltInstallerTest` 增加
  `auditE03NormalCases` 与 `auditE03ExistingDifferentRootFilesShouldBePreserved`。
- 使用原有 `HttpServer` 回环、`FabricService`/`QuiltService`、`VersionInstaller`、内存 `FileDownloader` 和合法 SHA-1；
  每个案例使用独立子目录、独立 `HttpServer` 与请求计数，未修改生产 HTTP 内容或安装逻辑。
- 符号链接能力独立探测成功；A/B/C/D/E/F/G/H 全部实际执行，没有符号链接条件跳过。
- 正常对照：E02-A/B/E/F/G/H 的文件统计为 1 test / 1 passed（`/tmp/b01-evidence/e02-normal.xml`）；
  E03 同（`/tmp/b01-evidence/e03-normal.xml`）。
- 预期保护失败：E02-C/D 与 E03-C/D 分别由独立预期断言执行；两组各 1 test /
  1 failed（每个 `assertAll` 两条失败，分别对应 C 与 D），不是编译失败，也不是安装逻辑异常；
  XML 为 `/tmp/b01-evidence/e02-protection.xml`、`/tmp/b01-evidence/e03-protection.xml`。
- 报告文本：`/tmp/b01-evidence/e02-normal.txt`、`e02-protection.txt`、`e03-normal.txt`、`e03-protection.txt`。

### 11.2 E02-A 至 E02-J 结果

> `版本目录提交（事件）` 与 `最终版本目录存在` 分开记录；E02-E 的最终目录不存在来自提交后的补偿删除，不是“版本从未提交”。
> E02-I/E02-J 为 B01-R1 补充实验，编号与第 15 节 OptiFine 决策矩阵无关。
> 根 API 是否成功发布：A/B/C/D/F/G/H/I/J 成功；E 失败（根仍为原目录，根 API 未发布）。

| 场景 | 安装结果/异常 | 根目标原始 → 最终 | 根身份变化 | 实例文件 | 根与实例 sameFile | 外部符号链接目标 | 版本目录提交（事件） | 补偿删除尝试 | 最终版本目录存在 | 共享库提交 | 临时残留/HTTP |
|---|---|---|---|---|---|---|---|---|---|---|---|
| E02-A 根不存在 | 成功，无异常 | `ABSENT` → `regular`，内容 `fabric-api-A`（hex `6661627269632d6170692d41`） | 不存在 → `(dev=2e,ino=764987)` | `fabric-api-A`，`(dev=2e,ino=764975)` | false | 不适用 | true | false | true | true | `[]` / 3 |
| E02-B 同字节 | 成功，无异常 | `regular` `fabric-api-B` → 同字节同身份 | `(dev=2e,ino=764994)` 不变 | `fabric-api-B` | false | 不适用 | true | false | true | true | `[]` / 3 |
| E02-C 同大小异内容 | 成功，无异常 | `regular` `fabric-api-C`（hex `6661627269632d6170692d43`）；外来原内容为 `xabric-api-C`（hex `7861627269632d6170692d43`）→ 被覆盖为 API 内容 | `(dev=2e,ino=764703)` → `(dev=2e,ino=764730)` | `fabric-api-C` | false | 不适用 | true | false | true | true | `[]` / 3；预期保护失败 `[已实测复现]` |
| E02-D 内容与大小不同 | 成功，无异常 | `regular` `fabric-api-D-longer`（hex `6661627269632d6170692d442d6c6f6e676572`）→ 被覆盖为 `fabric-api-D`（hex `6661627269632d6170692d44`） | `(dev=2e,ino=764737)` → `(dev=2e,ino=764764)` | `fabric-api-D` | false | 不适用 | true | false | true | true | `[]` / 3；预期保护失败 `[已实测复现]` |
| E02-E 根为目录 | 失败：`FileSystemException: ...fabric-api.jar: Is a directory` | `directory` → 原目录保留 | `(dev=2e,ino=765026)` 不变 | `ABSENT` | false | 不适用 | true（T01 插桩确认） | true | false（本机权限下清理成功） | true | `[]` / 3；版本先后提交再补偿删除，共享库仍保留 `[已实测复现]` |
| E02-F 根为有效符号链接（不同内容） | 成功，无异常 | `symlink-valid`（外部内容 `external-fabric-target-content`，hex `65787465726e616c2d6661627269632d7461726765742d636f6e74656e74`）→ `regular` `fabric-api-F` | 链接 `(dev=2e,ino=765061)` → `(dev=2e,ino=765088)` | `fabric-api-F` | false | 外部 `regular` 内容与 `(dev=2e,ino=765060)` 均不变 | true | false | true | true | `[]` / 3；替换链接而非外部目标 `[已实测复现]` |
| E02-G 根为始终悬空符号链接 | 成功，无异常 | `symlink-dangling` → `regular` `fabric-api-G`（`6661627269632d6170692d47`） | `(dev=2e,ino=765095)` → `(dev=2e,ino=765122)` | `fabric-api-G` | false | 外部路径仍不存在 | true | false | true | true | `[]` / 3；悬空链接被替换 `[已实测复现]` |
| E02-H API 为 null | 成功，无异常 | `ABSENT` → `ABSENT` | 不适用 | `ABSENT` | false | 不适用 | true | false | true | true | `[]` / 2（无 API 请求） |
| E02-I 外部同内容有效链接 | 成功，无异常 | `symlink-valid` → 仍为 `symlink-valid`，链接条目保留 | 链接 NOFOLLOW `(dev=2e,ino=803456)` 不变；跟随 fileKey `(dev=2e,ino=803453)` 等于外部文件 | `regular` `fabric-api`，`(dev=2e,ino=803476)`，hex `6661627269632d617069` | false（root-instance）；root-external `true` | 外部 `regular` 内容 `fabric-api`、fileKey `(dev=2e,ino=803453)` 均不变 | true | false | true | true | `[]` / 3；同内容链接被跟随复用，根依赖外部文件 `[已实测复现]` |
| E02-J 悬空链接在版本提交后生效 | 成功，无异常 | `symlink-dangling` → `symlink-valid`，链接条目保留 | 链接 NOFOLLOW `(dev=2e,ino=803418)` 不变；跟随 fileKey `(dev=2e,ino=803438)` 等于实例文件 | `regular` `fabric-api`，`(dev=2e,ino=803438)`，hex `6661627269632d617069` | true | 链接目标为实例 API（链接目标未改写；无外部独立文件） | true | false | true | true | `[]` / 3；版本提交后链接生效，root/instance 同一文件 `[已实测复现]` |

### 11.3 E03-A 至 E03-J 结果

> E03-E 的版本目录同样先提交后被补偿删除；E03-I/E03-J 为 B01-R1 对 Quilt 的独立实测，不能由 Fabric 结果代替。
> 根 API 是否成功发布：A/B/C/D/F/G/H/I/J 成功；E 失败（根仍为原目录，根 API 未发布）。

| 场景 | 安装结果/异常 | 根目标原始 → 最终 | 根身份变化 | 实例文件 | 根与实例 sameFile | 外部符号链接目标 | 版本目录提交（事件） | 补偿删除尝试 | 最终版本目录存在 | 共享库提交 | 临时残留/HTTP |
|---|---|---|---|---|---|---|---|---|---|---|---|
| E03-A 根不存在 | 成功，无异常 | `ABSENT` → `regular` `quilt-api-A`（`7175696c742d6170692d41`） | 不存在 → `(dev=2e,ino=765239)` | `quilt-api-A`，`(dev=2e,ino=765227)` | false | 不适用 | true | false | true | true | `[]` / 3 |
| E03-B 同字节 | 成功，无异常 | `regular` `quilt-api-B` → 同字节同身份 | `(dev=2e,ino=765246)` 不变 | `quilt-api-B` | false | 不适用 | true | false | true | true | `[]` / 3 |
| E03-C 同大小异内容 | 成功，无异常 | `regular` 外来 `xuilt-api-C`（`7875696c742d6170692d43`）→ 被覆盖为 `quilt-api-C`（`7175696c742d6170692d43`） | `(dev=2e,ino=764773)` → `(dev=2e,ino=764800)` | `quilt-api-C` | false | 不适用 | true | false | true | true | `[]` / 3；预期保护失败 `[已实测复现]` |
| E03-D 内容与大小不同 | 成功，无异常 | `regular` `quilt-api-D-longer`（`7175696c742d6170692d442d6c6f6e676572`）→ 被覆盖为 `quilt-api-D`（`7175696c742d6170692d44`） | `(dev=2e,ino=764807)` → `(dev=2e,ino=764834)` | `quilt-api-D` | false | 不适用 | true | false | true | true | `[]` / 3；预期保护失败 `[已实测复现]` |
| E03-E 根为目录 | 失败：`FileSystemException: ...quilted-fabric-api.jar: Is a directory` | `directory` → 原目录保留 | `(dev=2e,ino=765278)` 不变 | `ABSENT` | false | 不适用 | true（T02 插桩确认） | true | false（本机权限下清理成功） | true | `[]` / 3；版本先提交后补偿删除，共享库仍保留 `[已实测复现]` |
| E03-F 根为有效符号链接（不同内容） | 成功，无异常 | `symlink-valid`（外部 `external-quilt-target-content`，hex `65787465726e616c2d7175696c742d7461726765742d636f6e74656e74`）→ `regular` `quilt-api-F` | 链接 `(dev=2e,ino=765313)` → `(dev=2e,ino=765340)` | `quilt-api-F` | false | 外部 `regular` 内容与 `(dev=2e,ino=765312)` 均不变 | true | false | true | true | `[]` / 3；替换链接而非外部目标 `[已实测复现]` |
| E03-G 根为始终悬空符号链接 | 成功，无异常 | `symlink-dangling` → `regular` `quilt-api-G`（`7175696c742d6170692d47`） | `(dev=2e,ino=765347)` → `(dev=2e,ino=765374)` | `quilt-api-G` | false | 外部路径仍不存在 | true | false | true | true | `[]` / 3；悬空链接被替换 `[已实测复现]` |
| E03-H API 为 null | 成功，无异常 | `ABSENT` → `ABSENT` | 不适用 | `ABSENT` | false | 不适用 | true | false | true | true | `[]` / 2（无 API 请求） |
| E03-I 外部同内容有效链接 | 成功，无异常 | `symlink-valid` → 仍为 `symlink-valid`，链接条目保留 | 链接 NOFOLLOW `(dev=2e,ino=803529)` 不变；跟随 fileKey `(dev=2e,ino=803526)` 等于外部文件 | `regular` `quilted-fabric-api`，`(dev=2e,ino=803549)`，hex `7175696c7465642d6661627269632d617069` | false（root-instance）；root-external `true` | 外部 `regular` 内容 `quilted-fabric-api`、fileKey `(dev=2e,ino=803526)` 均不变 | true | false | true | true | `[]` / 3；同内容链接被跟随复用，根依赖外部文件 `[已实测复现]` |
| E03-J 悬空链接在版本提交后生效 | 成功，无异常 | `symlink-dangling` → `symlink-valid`，链接条目保留 | 链接 NOFOLLOW `(dev=2e,ino=803600)` 不变；跟随 fileKey `(dev=2e,ino=803620)` 等于实例文件 | `regular` `quilted-fabric-api`，`(dev=2e,ino=803620)`，hex `7175696c7465642d6661627269632d617069` | true | 链接目标为实例 API（链接目标未改写；无外部独立文件） | true | false | true | true | `[]` / 3；版本提交后链接生效，root/instance 同一文件 `[已实测复现]` |

### 11.4 E02/E03 关键判断

- 已有根目标且内容不同（C/D）时，当前实现静默覆盖用户文件、改变 fileKey，且安装仍返回成功；这是正式版本设置页可到达
  的 API 注册场景，不只是公共兼容入口 `[已实测复现]`。
- 根目标与实例目标并非所有场景都是两份独立普通文件：无链接普通文件场景 `sameFile=false`（E02-A/B/C/D）；
  E02-I/E03-I 外部同内容有效链接被跟随并保留复用，`sameFile(root,external)=true`、`sameFile(root,instance)=false`，
  根 API 依赖外部文件；E02-J/E03-J 安装前悬空、版本提交后生效的链接指向实例 API 并被保留，
  `sameFile(root,instance)=true`。实现没有主动把实例 jar 硬链接到根目录，但预置链接可使根路径与外部或实例文件
  成为同一物理文件 `[已实测复现]`。
- 根目标为普通文件同字节时复用是安全的；根目标为目录时共享库在版本提交前已 commit，`stage.commit` 随后已正式提交
  版本目录（`stage.isCommitted()==true`、`versionCommitted==true`），根复制失败后 `catch` 才执行尽力补偿删除，
  本机权限下最终版本目录不存在。最终目录不存在是补偿删除结果，不是“版本目录从未提交”；清理失败时目录可能保留，
  且共享库已提交不回滚 `[已实测复现]/[源码静态推断]`（T01/T02/T03）。
- 符号链接行为按目标状态拆分：E02-F/E03-F 不同内容有效链接被替换为普通文件，外部目标不变；E02-G/E03-G 始终悬空
  链接被替换为普通文件；E02-I/E03-I 外部同内容有效链接被保留复用；E02-J/E03-J 悬空链接在版本提交后生效并被保留。
  四类均不符合 B03 “非普通目标拒绝、同内容符号链接不复用、悬空链接不得按不存在处理、根/实例独立身份”的候选策略
  `[已实测复现]`。不能把 E02-F/G、E03-F/G 的结果推广到所有符号链接。

### 11.5 B01-R1 版本目录提交观测与符号链接补充实验

#### 11.5.1 环境与证据

- 隔离副本以 `5b04ac27829ed867eace98e60fb7828e9e69417a` 通过 `git archive HEAD` 创建于
  `/tmp/caml-b01r1.eFtY2C`，JDK 25.0.5.1、Linux x86_64/tmpfs；正式仓库未加入任何探针或测试开关。
- 仅在隔离副本向 `FabricInstallerTest` 与 `QuiltInstallerTest` 添加临时实验方法，并在临时辅助类与生产
  `ProfileLoaderInstaller` 中加入观测日志；观测日志不改变业务分支、捕获范围或提交行为。插桩运行完成后已恢复
  `ProfileLoaderInstaller.java` 与正式仓库逐字节一致，再运行未经插桩的生产实现。
- 证据路径：`/tmp/b01r1-evidence/instrumented-observations.txt`、`instrumented-t01-t02-final.txt`、
  `t01-t02-final.txt`、`e02-links.txt`、`e03-links.txt`、`instrumented-xml/`、`uninstrumented-xml/`。
  临时副本最终已删除；正式仓库保留本文件为唯一修改。

#### 11.5.2 B01-R1 T01/T02：版本目录提交与补偿删除

在隔离副本预先创建 `gameDirectory/mods/fabric-api.jar/`（T01）和
`gameDirectory/mods/quilted-fabric-api.jar/`（T02）制造根 API 文件与目录冲突，使用真实本地回环 HTTP 与合法哈希
执行安装。观测点按执行顺序如下（“存在”表示 `Files.exists` 为真，“共享库”列指出该点共享库目录中仍存在的 loader
库文件）：

| 场景/观测点 | `stage.isCommitted()` | `versionCommitted` | 实例 API | 版本目录 | 共享库 | 根目标 | 原始异常 |
|---|---|---|---|---|---|---|---|
| T01 after-stage-commit | true | true | 存在（regular） | 存在 | 存在（`fabric-lib-1.0.jar`） | directory | none |
| T01 before-copy-if-different | true | true | 存在（regular） | 存在 | 存在（`fabric-lib-1.0.jar`） | directory | none |
| T01 after-copy-failure | true | true | 存在（regular） | 存在 | 存在（`fabric-lib-1.0.jar`） | directory | `FileSystemException: ... Is a directory` |
| T01 after-compensating-delete | true | true | 不存在 | 不存在 | 存在（`fabric-lib-1.0.jar`） | directory | 同上（原异常未替换） |
| T02 after-stage-commit | true | true | 存在（regular） | 存在 | 存在（`quilt-lib-1.0.jar`） | directory | none |
| T02 before-copy-if-different | true | true | 存在（regular） | 存在 | 存在（`quilt-lib-1.0.jar`） | directory | none |
| T02 after-copy-failure | true | true | 存在（regular） | 存在 | 存在（`quilt-lib-1.0.jar`） | directory | `FileSystemException: ... Is a directory` |
| T02 after-compensating-delete | true | true | 不存在 | 不存在 | 存在（`quilt-lib-1.0.jar`） | directory | 同上（原异常未替换） |

- 观测确认：`stage.commit` 成功返回时版本目录已正式提交；根 API 复制失败进入 catch 后才执行补偿删除。
  `stage.isCommitted()` 与局部 `versionCommitted` 在删除后仍为 true，只反映“曾提交”事件，不代表最终目录存在。
- 最终断言（`t01-t02-final.txt`）：T01/T02 均 `versionDirExists=false`（本机权限下清理成功）、根目录保持原 fileKey
  （T01 `(dev=2e,ino=803320)`、T02 `(dev=2e,ino=803355)`）、共享库文件保留且内容分别为 `fabric-library`（14 字节）
  和 `quilt-library`（13 字节）、版本 staging 残留 `[]`、HTTP 请求各 3 次；Fabric 与 Quilt 结果均独立实测。

#### 11.5.3 B01-R1 T03：清理失败语义

- `ProfileLoaderInstaller.installLocked`（`ProfileLoaderInstaller.java:409-426`）：`stage.commit` 成功后将
  `versionCommitted` 置 true；根 API 复制抛出 IOException/RuntimeException/InterruptedException 后，`catch` 在
  `versionCommitted` 为 true 时调用私有 `deleteRecursively(targetVersionDirectory)`。
- `ProfileLoaderInstaller.deleteRecursively`（`:166-181`）：逐路径 `Files.deleteIfExists` 的 IOException 被忽略，
  `Files.walk` 的外层 IOException 也被忽略，方法返回 void 且不报告失败。因此版本目录补偿删除是尽力而为，现有部分
  IOException 被忽略，不能承诺所有平台/权限下最终版本目录一定删除。
- 本项为只读源码静态推断 `[源码静态推断]`；本轮未制造真实权限故障，也未进行删除失败故障注入。

#### 11.5.4 B01-R1 T05–T08：同内容链接与悬空链接转生效

- E02-I（Fabric 外部同内容有效链接）：`external.jar` 与 API 字节均为 `fabric-api`（hex `6661627269632d617069`），
  根 `mods/fabric-api.jar` 为指向外部文件的符号链接。安装成功；根仍为 symlink-valid，链接 NOFOLLOW fileKey
  `(dev=2e,ino=803456)` 不变，跟随 fileKey `(dev=2e,ino=803453)` 与外部文件相同；外部文件内容与 fileKey 不变；
  实例 API 为独立普通文件 `(dev=2e,ino=803476)`；`sameFile(root,external)=true`、`sameFile(root,instance)=false`；
  版本目录与共享库已提交、staging 残留 `[]`、HTTP 3 次。
- E02-J（Fabric 悬空链接在版本提交后生效）：安装前 `rootApi -> versions/fabric-test/mods/fabric-api.jar`，
  验证 `isSymbolicLink=true`、`exists(follow)=false`、`exists(NOFOLLOW)=true`、`exists(versionApi)=false`。
  安装成功后根仍为符号链接（链接 NOFOLLOW fileKey `(dev=2e,ino=803418)` 不变），跟随目标成为 regular file，
  fileKey `(dev=2e,ino=803438)` 与实例文件相同；`isRegularFile(root)=true`、`isRegularFile(version)=true`、
  `sameFile(root,version)=true`、两侧字节均为 `fabric-api`。链接自身属性（NOFOLLOW）与跟随后的实际文件属性分别记录，
  未混用两者的 fileKey。
- E03-I（Quilt 外部同内容有效链接）：外部文件与 API 均为 `quilted-fabric-api`（hex
  `7175696c7465642d6661627269632d617069`）；根链接 NOFOLLOW fileKey `(dev=2e,ino=803529)` 不变，跟随与外部
  fileKey `(dev=2e,ino=803526)` 相同；实例 `(dev=2e,ino=803549)`；`sameFile(root,external)=true`、
  `sameFile(root,instance)=false`；外部文件不变；版本目录与共享库已提交、残留 `[]`、HTTP 3 次。
- E03-J（Quilt 悬空链接在版本提交后生效）：安装前悬空状态四项断言全部通过；安装后链接 NOFOLLOW fileKey
  `(dev=2e,ino=803600)` 不变，跟随与实例 fileKey `(dev=2e,ino=803620)` 相同，`sameFile(root,version)=true`、
  两侧字节均为 `quilted-fabric-api`（hex `7175696c7465642d6661627269632d617069`）；版本目录与共享库已提交、
  残留 `[]`、HTTP 3 次。
- 原生产实现（未插桩）重新运行新增的同内容链接与悬空链接转有效测试：Fabric 3 项、Quilt 3 项共 6 tests 全部通过
  （未插桩 T01/T02 最终状态亦重新确认），0 skipped / 0 failures / 0 errors；证据在
  `/tmp/b01r1-evidence/uninstrumented-xml/`。插桩版 T01/T02 为 2 tests 通过，证据在 `instrumented-xml/`。

#### 11.5.5 B01-R1 T09：六类文件状态矩阵

| 类别 | 实验来源 | 是否跟随链接 | 是否复用原条目 | 是否替换原条目 | 是否改写外部目标 | 根路径与实例路径同一文件 | 满足 B03 候选策略 |
|---|---|---|---|---|---|---|---|
| A 外部有效链接，内容相同 | E02-I、E03-I | 是（`Files.isRegularFile` 跟随目标） | 是（保留链接条目并直接返回） | 否 | 否（外部文件内容与身份不变） | 否（root-external=true） | 否（同内容符号链接被复用，根依赖外部文件） |
| B 外部有效链接，内容不同 | E02-F、E03-F | 是（先跟随读取目标判定） | 否 | 是（链接条目替换为普通文件） | 否（外部目标不变） | 否 | 否（非普通对象应拒绝，不应替换） |
| C 始终悬空链接 | E02-G、E03-G | 否（跟随不存在；`isRegularFile=false`） | 否 | 是（悬空链接条目替换为普通文件） | 不适用（无真实外部目标） | 否 | 否（不得按不存在处理） |
| D 安装前悬空、版本提交后生效 | E02-J、E03-J | 是（提交后目标存在且 regular） | 是（保留链接条目） | 否 | 否（链接目标为实例 API，未改写） | 是（root/instance 同一物理文件） | 否（根与实例未保持独立身份） |
| E 已有独立普通文件，内容相同 | E02-B、E03-B | 不适用（普通文件） | 是（同字节同身份直接返回） | 否 | 不适用 | 否 | 是（符合“同内容普通文件复用”候选） |
| F 已有独立普通文件，内容不同 | E02-C/D、E03-C/D | 不适用（普通文件） | 否 | 是（覆盖为 API 内容，身份改变） | 不适用 | 否 | 否（B03 候选拒绝同名异内容；D02 待人工批准） |

#### 11.5.6 B01-R1 T10：平台能力探测

- 探针目录与目标文件的准备在能力异常捕获之外完成；仅将 `Files.createSymbolicLink` 放入能力判定捕获范围。
  仅 `UnsupportedOperationException`、`SecurityException`、`AccessDeniedException`，以及 `FileSystemException`
  中原因明确为操作不支持/权限拒绝的情况允许跳过；未知 IOException、路径冲突、夹具初始化错误均直接失败。
- 探针成功后，正式安装前创建链接的代码不在跳过捕获内，任何失败都会使测试真实失败，不会转为跳过。本机 tmpfs
  探针成功，E02-I/J、E03-I/J 全部实际执行，XML 均为 `skipped=0` `[已实测复现]`。

## 12. 整合包与外层事务

### 12.1 生产映射与外层调用

- `ModpackInstallRequestMapper.map`（`ModpackInstallRequestMapper.java:24-60`）只读取 `modrinth.index.json` 或
  `CurseForge manifest.json` 的 dependencies；`fabric-loader` 与 `quilt-loader` 分别构造
  `new LoaderSpec.Fabric(value, Optional.empty())`、`new LoaderSpec.Quilt(value, Optional.empty())`（`:47-48`），
  因此正式整合包路径不携带 Fabric/Quilt API。It does not parse Modrinth API/loader API as an extra artifact.
- `LoaderInstallDispatcher.installStaged`（`LoaderInstallDispatcher.java:75-102`）是整合包外层事务进入点：
  要求 `SharedLibraryTransaction.current(root) == transaction`（`:93-95`）并要求 stagedInstance 与 gameVersion
  实例锁已由当前线程持有（`:96-99`），然后以 `VersionIsolationMode.FULL` 分发（`:100-101`）。它在
  `LoaderSpec.Forge`/`OptiFine` 分支拒绝外层事务（`:129-133`、`:144-148`），所以正式整合包外层事务不会承载
  OptiFine 共享 Mod。
- `ModpackInstaller.installInternal`（`ModpackInstaller.java:189-247`）创建临时 `.caml-modpack-*.mrpack`（`:206`），
  为暂存版本使用 `versions/.caml-modpack-stage-<uuid>`（`:207-208`），用
  `InstallationCoordinator.withInstallLocks(gameDirectory, List.of(instance, minecraft, stagedInstance), ...)`
  持有实例锁并建立/复用共享库事务（`:219-243`）。内部 `VersionDirectoryStage.adopt(gameDirectory, instance,
  stagedDirectory)` 将该暂存目录最终移动到 `versions/<instance>`（`:223-224`、`:240`、`VersionDirectoryStage.java:57`）。
  它不在 `ModDirectoryLock` 内，因为目标目录是新建/暂存的。外层成功后 `libraryTransaction.commit`（`:238`）
  再 `stage.commitDirectory`（`:240`）；任何外层失败由 `VersionDirectoryStage.close`（`:215-228`）删除未提交暂存目录，
  并由共享库事务回滚已跟踪的库变更。

### 12.2 `ProfileLoaderInstaller` 四种组合

`commitLibraryTransaction` 在 `ProfileLoaderInstaller.installLocked`（`:303-428`）控制共享库提交；`apiVersion != null`
控制 `downloadApi`（`:393-398`）和根 `mods` 复制（`:412-419`）。四个组合如下：

| 组合 | API 下载位置 | 共享库提交/写锁 | `stage.commit` | 根 `mods` 写入与锁 | 外层/失败回滚 | 实际依据与风险 |
|---|---|---|---|---|---|---|
| A：`commitLibraryTransaction=true`，API 非空 | 下载到 `stage.directory()/mods`（`:396`） | `ProfileLoaderInstaller` 在 `:401-408` 执行 `materialize`、验证、`commit`；写锁保持到 `withInstallLocks` 事务关闭 | `:409-410` 在库 commit 后正式提交版本目录 | `:412-419` 在库 commit 后复制到根 `gameDirectory/mods`；共享库写锁此时仍被持有，但无 `ModDirectoryLock` | 无外层事务由调用方回滚；根复制失败时版本目录已先提交，`catch`（`:422-426`）尝试尽力补偿删除，最终目录是否保留取决于清理结果；已提交共享库不回滚；库 commit 前失败可回滚库 | E02/E03 已实测正常/覆盖/目录/符号链接行为；T01/T02 确认目录失败先提交版本目录再补偿删除、共享库保留 `[已实测复现]`；跨资源回滚不完整 `[源码静态推断]` |
| B：`commitLibraryTransaction=true`，API 为空 | 不下载 API；不写 stage `mods/API` | 同上，库事务由 Profile 提交；写锁持有至事务关闭 | `:409` | 不写根 `mods` API；无下层 API 冲突 | 无根 API 残留；库 commit 后版本提交失败时库仍保留 | 正式 Fabric/Quilt 不带 API 的子路径；`FabricInstallerTest`/`QuiltInstallerTest` 的 `apiVersion` 为空时可验证基础安装 `[已有测试证明]` |
| C：`commitLibraryTransaction=false`，API 非空 | 下载到 stage `mods`（`:396`） | 不材料化/不提交调用方事务；Profile 不持有共享库写锁（`:401` 条件为 false） | `:409` 仍执行并发布版本目录/stagedInstance | `:412-419` 在 stage commit 后写入根 `mods`；此时没有 `ModDirectoryLock`，也没有本次调用取得的共享库写锁 | 调用方事务回滚只回滚其库变更；根 API 不由 `SharedLibraryTransaction` 跟踪；外层 `ModpackInstaller` 若失败会删除 outer stage，但不会删除已写根 API | 隔离 `LoaderSnapshotTest` 探针（非正式测试改动）实测外层事务回滚后 `versions/fabric-staged` 与 `mods/fabric-api.jar` 都存在 `[已实测复现]`；正式 Modpack mapper API 为空因此该残留不在正式整合包触发 `[源码静态推断]` |
| D：`commitLibraryTransaction=false`，API 为空 | 不下载 API | 不提交调用方事务；调用方负责 | `:409` 仍执行并发布版本目录/stagedInstance | 不写根 `mods` API | 外层成功时由调用方提交库并提交版本（`ModpackInstaller.java:233-240`）；外层失败时库回滚、outer stage 清理；直接 `LoaderInstallDispatcher.installStaged` 调用方需自行清理已提交版本目录 | `ModpackInstaller` 外层失败回归 `[已有测试证明]`（`ModpackInstallerTest#rollsBackLoaderLibrariesWhenModpackContentFails` 等）；直接 staged 调用无外层版本清理保证 `[源码静态推断]` |

### 12.3 正式与非正式组合的边界

- 正式整合包（Modrinth/CurseForge）只走组合 D：Map 固定空 API，`ModpackInstaller` 负责实例锁、库事务、暂存内容、
  库 commit 与版本目录发布；但若未来整合包需要 Fabric/Quilt API，必须先把 API 与根 `mods` 纳入外层事务/目录锁，
  不能直接改为组合 C 而不处理回滚 `[拟议行为]`。
- 正式版本设置页（`DownloadVersionSetupView` → `LoaderSelectionMapper.java:35-39`）可把非空 API 放入
  `InstallRequest`，随后 `BackendDownloads.installInstance` → `LoaderInstallDispatcher.installNew` 走组合 A；
  它的根 API 失败/覆盖问题属于正式路径 `[已实测复现]`（E02/E03）。
- `LoaderInstallDispatcher.installStaged` 是公共 API，外部代码可构造非空 API 并传的外部事务，属于组合 C 的理论/公共调用；
  未发现正式生产调用者 `[源码静态推断]`。不能用“正式整合包 API 为空”来否认组合 C 的公共边界风险。

## 13. 锁组合与潜在竞争

### 13.1 固定锁顺序与作用域

当前核心锁顺序为：`InstanceInstallLock`（按实例，跨进程文件锁 + 进程内 `ReentrantLock`）
→ `ModDirectoryLock`（按规范化绝对 `modsDirectory`，同 JVM 公平锁）
→ `SharedLibraryTransaction` 写锁（按 `libraries` 根，`SharedLibraryLock` 读写锁 + 文件锁）
→ `PendingOptiFineMod.DIRECTORY_LOCKS` 条纹锁（按目标父目录，同 JVM）
→ `SettingsStore.writeLock`（最内层，`SettingsService` 实例级）。

源码依据：`InstanceInstallLock.java:23-101`、`ModDirectoryLock.java:34-125`、`SharedLibraryTransaction.java:344-373`、
`PendingOptiFineMod.java:45-47`、`:368-372`、`OptiFineInstaller.java:356-360`、`InstallationCoordinator.java:104-155`。
`ModDirectoryLock` 和 `PendingOptiFineMod` 条纹锁都没有跨进程文件锁；`InstanceInstallLock` 按实例文件锁，不能覆盖两个
NONE 实例共享根 `mods` 的跨进程互斥 `[源码静态推断]`。
API 根发布当前不在 `ModDirectoryLock` 内；后续协调必须保持既有顺序，禁止将 `ModDirectoryLock` 反向嵌套到共享库写锁
内部，也不得用共享库写锁替代 Mod 目录锁 `[拟议行为]`。

### 13.2 组合表

| 组合 | 共享实际目录 | 可能共享目标文件 | 同一 `ModDirectoryLock`/实例锁 | 共享库事务保护 | 已有真实竞争测试 | 结论与后续保护 |
|---|---|---|---|---|---|---|
| 普通下载 vs OptiFine NONE | 是，根 `mods`（两种 NONE）；FULL 实例各自版本目录，物理分离 | 仅当普通下载文件名与 OptiFine 目标同名 | 是（`ModDirectoryLock`）；实例锁可能不同 | 普通下载不使用共享库事务，OptiFine 使用 | 有：`OptiFineSharedModConcurrencyTest#c19`、`#c20`、`#c23`、`#c24` | R7 已覆盖 `[已有测试证明]` |
| 普通下载 vs OptiFine FULL | 普通下载视隔离；OptiFine FULL 写版本 staging/final | 若同一 FULL 实例且同名可能，但 OptiFine 只在 staging 发布 | 不共享根目录锁；实例锁可因新旧实例不同而不同 | OptiFine 使用库事务，普通下载不依赖它 | 无专门组合测试 | 版本 staging 通常新建/唯一，最终同名写入窗口仍需 B03/统一目录锁评估 `[源码静态推断]`/`[尚未验证]` |
| 普通下载 vs Fabric API | 普通下载 NONE 根 mods；Fabric API 总写根 mods + 实例 mods | 是，若同名（如 `fabric-api.jar`） | 否：Fabric 不取 `ModDirectoryLock`；实例锁通常不同 | 普通下载不取；Fabric 直接安装以共享库写锁覆盖库 commit/复制，但不保护普通下载 | 无专门测试 | 未保护；E02-C/D 已实测覆盖；需要 B03/目录锁协调 `[已实测复现]`/`[源码静态推断]` |
| 普通下载 vs Quilt API | 同上 | 是，若同名 `quilted-fabric-api.jar` | 否 | 同 Fabric | 无专门测试 | 未保护；E03-C/D 已实测覆盖 `[已实测复现]` |
| 实例更新 vs Fabric API | 更新按实例隔离；Fabric API 写根 + 实例 | 是，若更新目标与 API 同名 | 否：更新取 `ModDirectoryLock`，Fabric 不取；实例锁可能不同 | 更新不使用共享库事务；Fabric 直接 commit 后复制 | 无专门测试 | 未保护；更新源/目标复核无法看到 API 目录锁外写入 `[源码静态推断]` |
| 实例更新 vs Quilt API | 同上 | 是，若同名 `quilted-fabric-api.jar` | 否 | 同上 | 无专门测试 | 未保护 `[源码静态推断]` |
| 实例启停 vs Fabric/Quilt API | NONE 跨实例共享根 mods；FULL 独立 | 是，同名 API/Mod 冲突时 | 启停取实例锁 + `ModDirectoryLock`；API 取自己实例锁但不取目录锁，跨实例不同 | 启停不使用共享库事务 | 无专门测试（跨实例 NONE） | 跨实例 NONE 未保护；不能依赖“API 是新实例”掩盖共享根 `[源码静态推断]` |
| OptiFine NONE vs Fabric API | 是，根 mods | 通常文件名不同；公共 API 可自定义文件名 | OptiFine 取 `ModDirectoryLock`，Fabric 不取；若都为直接安装，共享库写锁在 OptiFine materialize/commit 与 Fabric commit/copy 期间间接互斥 | 两者均使用共享库事务时，写锁可能间接串行阶段 | 无专门 API 竞争测试 | 无显式 Mod 目录锁；共享库写锁只是间接保护，staged/无写锁路径不适用；需要显式覆盖 `[源码静态推断]`/`[尚未验证]` |
| OptiFine NONE vs Quilt API | 同上 | 同上 | 同上（Quilt 共用 Profile 路径） | 同上 | 无专门测试 | 同上 `[源码静态推断]` |
| Fabric API vs Quilt API | 是，根 mods；各自实例 mods 不同 | 通常不同文件名，逻辑上可同名 | 否：均不取 `ModDirectoryLock`；直接安装共享库事务 commit 的写锁会覆盖到 API 复制，外层 staged 组合 C 无写锁 | 直接安装依赖共享库写锁的间接覆盖；staged 路径不依赖 | 无专门测试 | 不能宣称安全；必须用显式根 API 锁/安全发布规则验证 `[源码静态推断]`/`[尚未验证]` |
| 两个 Fabric 实例同名 API | 是，根 mods；两个版本目录不同 | 是 | 实例锁不同；无共同 `ModDirectoryLock`；直接安装事务写锁间接串行提交/copy | 直接安装共享库写锁；staged 路径无 | 无专门 API 并发测试 | 间接串行不是 API 合同；同一游戏目录以外/未来事务路径会失效 `[尚未验证]` |
| 两个 Quilt 实例同名 API | 同上 | 是 | 同上 | 同上 | 无专门测试 | 同上 `[尚未验证]` |
| NONE 与 FULL | NONE 根；FULL 版本目录；API 例外（Fabric/Quilt 总写根） | 普通 Mod/OptiFine 不共享；API 可能共享根 | 普通路径按实际目录锁分离；API 无目录锁 | FULL/NONE 各自安装事务可共享同一 libraries 锁 | 有：`SharedModDirectoryConcurrencyTest#s12`（NONE vs 强制 FULL 整合包） | 普通路径分离有测试 `[已有测试证明]`；API 的根写入仍是例外 `[已实测复现]` |
| 同一游戏目录、不同实例 | NONE 实例共享根 `mods`；FULL 实例各自版本 mods | NONE 是；FULL 否；API 根可交叉 | 同一 NONE 共享 `ModDirectoryLock`；FULL 不同实例目录不同、实例锁按实例身份不同；API 无目录锁 | NONE/FULL 普通路径共享库根/实例锁；API 例外 | 有：`SharedModDirectoryConcurrencyTest#s11`、`#s13`、`#s14`、`#s15`、`#s34`、`#s35`、`OptiFineSharedModConcurrencyTest#o02`、`#o03` | 普通 NONE/FULL 范围有 R7 证据；API 仍需 B03 `[已有测试证明]`/`[源码静态推断]` |
| 不同游戏目录 | 否 | 否（除非外部文件系统别名） | 否；不同根锁 | 不同 `libraries` 根，事务独立 | 有：`ModDirectoryLockTest#l02`、`OptiFineSharedModConcurrencyTest#o04` | 不同游戏目录不互相阻塞 `[已有测试证明]`；符号链接/挂载点别名未验证 `[尚未验证]` |
| 整合包外层事务 | 暂存版本目录唯一；官方 API 空不写根 | 同暂存实例内可受 overrides/下载冲突检查；非空 API 可共享根 | 实例锁覆盖 [instance, minecraft, stagedInstance]；无 `ModDirectoryLock`；不同实例锁不同 | 外层 `SharedLibraryTransaction` 覆盖库；API 根不在事务 | 有：`ModpackInstallerTest#publishes...`、`#rollsBackLoaderLibraries...`、`#rejectsModpackFileThatConflictsWithOverride`，以及隔离 `LoaderSnapshotTest` 探针 | 官方 API 空时无根 API；非空公共 staged API 会留下根文件/版本目录，需 B03/独立后续跨资源事务设计决策 `[已实测复现]`/`[源码静态推断]` |
| API 根符号链接/悬空链接别名 | 根路径可能跟随到外部文件（E02-I/E03-I）或实例 API 文件（E02-J/E03-J），物理上共享同一文件 | 是（与外部文件或实例文件共享） | 否：API 根复制不取 `ModDirectoryLock`；实例锁不覆盖外部文件 | 直接安装仅有共享库写锁间接覆盖；staged 无写锁 | 有：E02-I/J、E03-I/J 行为实测 | 根 API 别名不在 R7 锁模型内；B03 必须在版本提交前及正式发布前分别执行 `NOFOLLOW_LINKS` 检查，禁止复用符号链接且保持锁顺序 `[已实测复现]`/`[源码静态推断]` |

## 14. 回滚责任与取消边界

### 14.1 各路径责任

- **OptiFine NONE/Modern Forge**：临时文件在 `PendingOptiFineMod.prepare` 创建；`temporary` 由 `close` 在开始时删除
  （`PendingOptiFineMod.java:294-300`）；只有 creator、未 retained、最后一个 participant 且通过 `matchesCreatedFile` 才由
  `fileDeleter.deleteIfExists` 回滚目标（`:315-330`）。`close` 不抛出 IOException，而是把清理失败记录日志并继续释放
  `TARGET_STATES`（`:335-352`），因此调用者可能只看到原始安装异常、看不到清理失败。共享库回滚由
  `SharedLibraryTransaction.close` 在库事务未 commit 时执行（`SharedLibraryTransaction.java:298-342`）；库 commit 后不再回滚。
  目录锁在 `completeInstallation` finally 中先 `pending.close` 再释放（`OptiFineInstaller.java:379-386`）。
- **普通 MOD 下载**：网络在目录锁外，提交在目录锁内；`cleanupStaging` 在 `execute` 外层 finally，删除已确认所有权的
  staged 文件、身份凭据和目录；发布后清理失败保守保留（`ModDownloadTransaction.java:967-1074`）。下载/校验/提交失败不删除
  已存在且未被替换的旧目标，发布成功后不再提供事务回滚。
- **实例 MOD 更新**：备份目录在 staging；发布或 `persist.write` 失败时在 `ModDirectoryLock` 内回滚；不完整回滚保留 staging
  和恢复资料（`ModUpdateTransaction.java:142-161`、`:436-497`）。发布后不再检查取消；失败的主异常保留，回滚/清理异常
  以 `suppressDistinct` 追加（`:509-519`）。
- **实例 MOD 启停**：移动失败 `rollbackMove` 只在新源位置空时 `createOnly` 回原路径，不覆盖已占用外来文件
  （`ModToggleTransaction.java:549-570`）；失败后凭据清理失败保守保留身份链接（`:629-780`）。配置写入失败也进入
  `rollbackMove`；没有下载取消令牌，不能通过 `token.cancel()` 退出等待。
- **Fabric/Quilt API**：API 下载完成后由共享库事务管理 loader 库；`stage.commit` 先正式提交版本目录（`:409-410`），
  根 API 复制失败时 `catch` 才尝试补偿删除版本目录（`:422-426`，尽力而为，部分 IOException 被忽略），不覆盖主异常，
  不回滚已提交共享库，也不回滚根 API。`copyIfDifferent` 无取消令牌参数，stage commit 之后复制根 API 不检查取消
  （`:412-419`）；根为同内容符号链接或版本提交后生效的悬空链接时直接复用并保留链接（E02-I/J、E03-I/J）。
- **整合包/外部事务**：`ModpackInstaller` 删除临时归档（`:244-246`）；未提交 outer stage 由
  `VersionDirectoryStage.close` 递归删除（`:215-228`）；共享库回滚由外层事务负责；正式 API 为空不写根 API，非空公共
  staged 调用根 API 不受回滚保护（见第 12 节）。

### 14.2 取消检查与控制边界

| 路径 | 取消检查点 | 发布后取消行为 | 等待锁的取消能力 |
|---|---|---|---|
| 普通 MOD 下载 | `ModDownloadTransaction.java:175`、`:185`、`:205`、`:208`、`:211`、`:213`、`:223`；`ModService.java:202` 外层 token | 发布成功返回后取消不撤销；发布前取消不发布 | `ModDirectoryLock.acquire(..., token)` 支持 token；实例锁不支持 token，物理中断可用（`ModResourceLockIntegrationTest#c41`） |
| 实例 MOD 更新 | `ModUpdateTransaction.java:98`、`:105`、`:107`、`:117`、`:120`、`:124` | 发布/配置提交后不再回滚已提交结果 | 目录锁支持 token；实例锁不支持 token；网络阶段释放目录锁 |
| 实例 MOD 启停 | 无 `DownloadCancellationToken` 参数；仅依赖外层实例锁及目录锁中断 | 无取消回滚协议（调用者只能中断） | `ModDirectoryLock.acquire` 默认等待/物理中断；无 token |
| OptiFine 完整安装 | `OptiFineInstaller.java:278`、`:355`、`:362`、`:365`；installer/runner 内部也有检查 | `libraryTransaction.commit` 之后不再响应普通取消；已有测试 `ignoresCancellationAfterSharedLibrariesAreCommitted`、`publishesPendingModAndKeepsItAfterLateCancellation` | 目录锁支持 token；共享库写锁无 token，仅 `InterruptedException` 转 IOException（`SharedLibraryTransaction.java:351-357`） |
| Fabric/Quilt API | `ProfileLoaderInstaller.java:317`、`:355`、`:406`、下载层 token；stage commit 后根复制无取消检查 | 版本/库提交后不再因迟到取消回滚；根复制失败仅触发版本目录尽力补偿删除，共享库和已选路径不回滚 | 实例锁不支持 token；目录锁未使用（无 `ModDirectoryLock`） |
| 整合包外层 | `ModpackInstaller.java:202`、`:211`、`:218`、`:230`、`:232`、`:237`、`:239`、`:259`、`:263`、`:271`、`:276`、`:352`、`:380`、`:425`、`:497`；`SafeArchiveExtractor` 每项 | `libraryTransaction.commit`/`stage.commitDirectory` 后不再取消回滚；最终目录已发布 | 实例锁不支持 token；外层事务写锁使用等待中断；内容下载 token 在读取阶段检查 |

## 15. T01–T20 OptiFine 回滚决策矩阵

> 本表把当前实际行为、现有测试、实验观察、目标行为和修复建议分开；B02a/B02b 是本审计建议分工，尚未批准。
> B02a 限于独立文件隔离/复核辅助与独立临时目录测试；B02b 限于接入 `PendingOptiFineMod` 并保持既有参与者、锁、
> 按键移除活动状态与异常语义。跨启动持久化、扫描器、后台回收、跨资源全局事务、跨进程互斥与共享库提交框架属独立后续候选。

| 编号 | 场景 | 当前实际行为 | 现有测试 | 实验观察 | 目标行为 `[拟议行为]` | 建议 B02a/B02b | 未解决风险 |
|---|---|---|---|---|---|---|---|
| T01 | 目标原本不存在，成功提交 | `createOnly` 创建目标，`markCommitted` 设置 retained，close 保留 | `PendingOptiFineModTest#closeWithoutCommit...`、`#publishesPending...`、`OptiFineShared... o07`；`[已有测试证明]` | E01-A 未提交 close 正常删除；成功提交路径不触发删除 | 成功保留；未提交失败只删自建目标 | 常规可保留现有；B02a 可统一隔离实现 | 无额外 [已有测试证明]（正常路径） |
| T02 | 原目标存在且内容一致 | `joinExistingTarget` 加入非创建者状态，不取得删除权，close 保留原文件 | `#reusesByteIdenticalExistingTargetWithoutDeletionOwnership`；`[已有测试证明]` | E02-B/E03-B 对 API 路径显示同字节复用（非 OptiFine 目标） | 复用不取得删除权 | 否 | 若同字节对象被替换成同内容不同身份，文件身份/外部语义 `[源码静态推断]` |
| T03 | 原目标存在且内容不同 | `publishUnderLock` 抛 `optifineModConflict`，保留原目标 | `#rejectsDifferentExistingTargetAndPreservesOriginal`、`#rejectsOtherOptiFineVersionInSharedMods`；`[已有测试证明]` | E02-C/D/E03-C/D 证明 API 路径相反，会覆盖用户不同内容 | 拒绝覆盖并保留原文件 | B02a（若统一冲突回滚）可选；B03 覆盖 API 路径 | API 路径已覆盖 `[已实测复现]`；OptiFine 拒绝本身 [已有测试证明] |
| T04 | 当前任务创建且成功提交 | `completed=true`/`retained=true`，所有参与者 close 不删除 | `#creatorCommitAfterReuserFailure...`、`#reuserCommitPrevents...`、`#publishesPendingModAndKeepsItAfterLateCancellation`；`[已有测试证明]` | E01-A 未提交失败删除；成功提交与保留逻辑由测试证明 | 实现一次提交后不可回滚目标 | 否 | 库 commit 后版本失败时目标保留的边界见 T19 `[源码静态推断]` |
| T05 | 当前任务创建但安装失败 | `completeInstallation` 失败在 stage commit 前时，`pending.close` 删除自建目标；库已 commit不回滚 | `#closeWithoutCommitRollsBackCreatedTarget`、`OptiFineInstallerCommitTest#versionDirectoryFailureBeforePublish...`；`[已有测试证明]` | E01-A 证明正常删除；E01-B–F 证明最终窗口不安全 | 只删除仍属于当前事务的对象；跨资源失败状态可追踪 | B02a 建议统一隔离移位；库/版本不一致恢复策略属独立后续或 B03，不纳入 B02b 必做 | 版本/库部分提交与最终窗口 `[已有测试证明]`/`[已实测复现]` |
| T06 | 创建者失败，复用者成功 | 复用者 `markCommitted` 设置 retained；创建者 close 不删除 | `#concurrentReuserCommitAndCreatorRollbackKeepSharedTarget`、`#reuserCommitPrevents...`；`[已有测试证明]` | 未额外重复实验；状态测试覆盖 | 任一提交保留目标 | 否 | 多参与者崩溃/状态持久化未覆盖 `[尚未验证]` |
| T07 | 创建者成功，复用者失败 | 创建者 retained，复用者 close 不删除 | `#creatorCommitAfterReuserFailureKeepsSharedTarget`；`[已有测试证明]` | 状态测试覆盖 | 提交保留目标 | 否 | 同上 |
| T08 | 所有参与者失败 | 最后一个 close 在 matchesCreatedFile 为真时删除；final check 后替换会误删 | `#concurrentBothFailuresRemoveSharedTarget`、`#bothFailuresRemoveTargetAfterCreatorClosesFirst`、`#bothFailuresRemoveTargetAfterReuserClosesFirst`；`[已有测试证明]` | E01-B–F 在最终检查后替换对象确认删除含外来对象/目录/链接 `[已实测复现]` | 只有隔离位置复核确认属于事务的对象才删除；外来对象保留 | B02a 必须；B02b 保留隔离恢复文件与位置诊断，活动状态仍按键移除 | 当前最终窗口 `[已实测复现]` |
| T09 | 已有旧代次状态 | `TARGET_STATES.get(target)==state` 与身份/SHA 复核阻止旧代删除新文件 | `#oldTaskCommitDoesNotProtect...`、`#oldTaskCloseDoesNotRemove...`；`[已有测试证明]` | 旧代次测试覆盖 | 新代次身份永远不被旧代删除 | B02a 可复用隔离；代次持久化属独立后续候选，不纳入 B02b 必做 | fileKey 不可用及时间戳碰撞降低代识别 `[尚未验证]` |
| T10 | fileKey 不可用 | `FileIdentity` 退化为 size/mtime/creationTime；下载/更新/启停另走硬链接凭据；不能把两个 null 当同一身份 | `PendingOptiFineModTest#identityWithoutFileKeyIgnoresTunneledCreationTime`；`ModDownloadTransactionTest`/`ModToggleTransactionTest` 相关硬链接用例（部分平台跳过）；`[已有测试证明]/[尚未验证]` | 本次 Linux 提供真实 fileKey；无 fileKey 场景仅由既有测试和条件跳过分析 | 无法可靠确认身份时保留恢复资料并报告未知，不用弱身份删除 | B02a 保留未确认对象；B02b 保留位置诊断且不覆盖主异常；平台能力合同可选后续 | 无 fileKey 平台实际验证 `[尚未验证]` |
| T11 | 身份读取失败 | 发布后身份捕获失败 → `markPublishedOwnershipUnknown` 无删除权；close 身份检查 IOException → 保留目标；但 `TARGET_STATES` 仍移除 | `#preservesExternalReplacementWhenPublishedIdentityCannotBeRead`；`[已有测试证明]`；回滚阶段读取失败为 `[源码静态推断]` | E01 未注入身份读取失败；已有测试覆盖发布捕获失败 | 无法确认身份时保留隔离对象及可诊断恢复资料 | B02a 保留未确认对象；B02b 报告位置诊断并保持按键移除已结束活动状态语义 | close 仅日志、不传播清理错误；恢复状态丢失 `[源码静态推断]` |
| T12 | 外来同内容替换 | close 前替换测试会因身份不匹配保留；最终身份检查后替换时 E01-C 删除同内容外来文件 | `#closePreservesExternallyReplacedFileWithIdenticalBytes`；`[已有测试证明]`（close 前）；E01-C `[已实测复现]`（最终窗口） | E01-C 目标被删除，保存原文件存在 | 同内容但不同身份也必须保留 | B02a 必须 | 不能以内容相同替代对象身份 `[已实测复现]` |
| T13 | 外来不同内容替换 | close 前保留；最终检查后 E01-B 删除外来文件 | `#closePreservesExternallyReplacedFile`；`[已有测试证明]`（close 前）；E01-B `[已实测复现]` | E01-B 外来文件消失 | 外来不同内容必须保留 | B02a 必须 | 最终窗口 `[已实测复现]` |
| T14 | 最终身份检查后替换 | 当前 `fileDeleter.deleteIfExists(target)` 无条件按路径删除；E01-B/C/D/E/F 全部误删 | 无正式测试覆盖该窗口；`[已实测复现]` | E01-B/C/D/E/F：外来普通文件/目录/链接均被删除（外部真实文件未改） | 先移动至私有隔离位置，复核隔离对象身份/内容后才删除；原路径占用时不覆盖 | B02a 必须；B02b 保留隔离文件与位置诊断、不覆盖主异常 | 仅增加一次检查仍有 TOCTOU `[源码静态推断]` |
| T15 | 回滚删除失败 | `close` 捕获 IOException 后记录日志，仍 `removeState`；目标保留但状态消失；`failedRollback...` 证明后续复用不误删 | `#failedRollbackRemovesStateSoFutureReuseCannotDeleteFile`；`[已有测试证明]` | E01 使用真实删除成功；无删除失败实测（既有测试覆盖） | 删除失败保留隔离文件与位置诊断，区分主异常与清理异常；不无限期保留已结束活动状态 | B02a 返回清理结果/信息；B02b 保留诊断并用 suppressed，不破坏按键移除 | 当前清理失败不可从返回值观察 `[源码静态推断]` |
| T16 | 恢复路径已被外来文件占用 | `ModToggleTransaction.rollbackMove`/`ModUpdateTransaction.rollbackModUpdate` 拒绝覆盖占用路径，保留旧目标/staging，追加 suppressed | `ModUpdateTransactionTest#t20`、`#t22`、`#t23`、`#t127`...；`ModToggleTransactionTest#t106`–`#t108`；`[已有测试证明]` | 未额外重复实验；源码确认 `existsNoFollow` 与 `requireAbsent` | 拒绝覆盖外来文件，保留 restore/quarantine 资料并报告冲突 | B02a 可复用隔离目录；统一恢复资料/UI 属独立后续候选，不纳入 B02b 必做 | 恢复资料可能长期残留，无统一人工恢复 UI `[源码静态推断]` |
| T17 | 取消发生于发布前 | `completeInstallation` 在 `:355`/`:362`/`:365` 抛取消，`pending.close` 清理临时文件，不发布共享 Mod | `OptiFineInstallerCommitTest#cancelledBeforePublishDoesNotCreateSharedMod`、`#stillCancelsBeforeSharedLibraryCommit`；`[已有测试证明]` | 未额外重复实验 | 取消不创建共享目标 | 否 | 取消等待实例锁不可唤醒仅在物理中断时响应 `[已有测试证明]` |
| T18 | 取消发生于发布后 | `completeInstallation` 在发布后没有 token 检查，继续库 commit/stage commit；迟到取消保留目标 | `#publishesPendingModAndKeepsItAfterLateCancellation`、`#ignoresCancellationAfterSharedLibrariesAreCommitted`；`[已有测试证明]` | 未额外重复实验 | 明确“库 commit 后不可取消回滚”，与当前结果一致；跨资源失败另定义 | 跨资源事务状态属独立后续候选；B02a 不用于取消回滚，B02b 不扩展取消协议 | 取消发生在 publish 与 stage commit 之间仍继续发布，需文档/消费者合同 `[已有测试证明]` |
| T19 | 版本提交失败 | stage commit 前抛 IOException → 回滚共享 Mod；`stage.isCommitted()==true` 后 `relocate` 异常 → `markCommitted` 保留共享 Mod；共享库已 commit 不回滚 | `#versionDirectoryFailureBeforePublish...`、`#versionDirectoryFailureAfterPublish...`；`[已有测试证明]` | 未额外重复实验；源码确认两条分支 | 以版本目录是否已提交为裁决边界，保留/回滚共享 Mod 与版本一致；库不一致需显式恢复/告警 | 跨资源恢复属独立后续候选；B02a 仅在回滚窗口采用隔离删除，B02b 不改跨资源策略 | 库已 commit、版本未 commit 的部分成功状态 `[已有测试证明]` |
| T20 | 外层共享库事务回滚 | OptiFine dispatcher 拒绝外层事务；Fabric/Quilt staged 非空 API 的根文件不在外层事务，回滚后根文件（及直接 staged 的版本目录）保留 | 正式 `LoaderSnapshotTest#stagedFabric...` 未断言根 API；隔离附加断言 `[已实测复现]`；正式 Modpack mapper API 空 `[源码静态推断]` | 隔离 `LoaderSnapshotTest` 探针：外层事务关闭后 `mods/fabric-api.jar` 存在、`versions/fabric-staged` 存在（`[已实测复现]`） | 根 API 与版本目录要么纳入外层事务并可回滚，要么在 API 非空时明确拒绝 staged/外层组合；不能静默残留 | B03/独立后续跨资源事务；B02a 不解决 API 根发布，B02b 不承担外层 API 合同 | 正式整合包 mapper 空 API 暂不触发，公共 `installStaged` 非空 API 风险 `[源码静态推断]` |

## 16. B02a/B02b 设计建议

> 本节均为 `[拟议行为]`，不是已批准决定，不包含生产代码修改。B01-R1 收紧范围：B02a 只做独立文件隔离回滚辅助能力；
> B02b 只做将该能力接入 `PendingOptiFineMod` 并保持既有参与者、锁与异常语义。跨启动持久化、自动恢复扫描器、
> 后台回收器、跨资源全局事务、跨进程互斥与共享库提交框架修改均不属于 B02a/B02b 必做范围，列为独立后续候选。

### 16.1 B02a：独立文件隔离与恢复辅助类

B02a 限于以下范围：

1. 独立文件隔离与恢复辅助类：在目标同文件系统创建私有隔离位置，支持单个已发布文件的隔离移动/恢复。
2. 单个已发布文件的回滚保护：只针对已发布文件对象的最终回滚删除提供辅助，不扩展为多文件事务框架。
3. 文件身份与内容复核：在隔离位置复核 fileKey/身份凭据、大小、内容/哈希；身份不符不得删除；fileKey 不可用、
   硬链接不可用或读取失败时保守保留并报告，不得把两个 null 或仅 size/mtime 相等当作同一身份。
4. 恢复冲突时保留隔离文件：若原路径已被占用，不覆盖占用者，保留隔离对象及其位置信息。
5. 结果与异常信息：返回隔离/复核/删除结果和清理失败信息，保留可诊断的路径、原因与 suppressed 信息。
6. 独立临时目录测试：使用真实临时目录验证隔离移动、身份不符、恢复冲突、删除成功/失败与异常信息，不依赖真实游戏目录。

B02a 不包含：跨启动恢复记录持久化、自动恢复扫描器、后台文件回收器、跨资源全局事务、跨进程绝对互斥、修改共享库
提交框架。隔离移动方案仍依赖人工决策 D01（是否允许原路径短暂空缺），未获批准前不得实施 `[拟议行为]`。

### 16.2 B02b：接入 `PendingOptiFineMod` 回滚

B02b 限于以下范围：

- 接入 `PendingOptiFineMod` 回滚：仅在既有最终参与者回滚条件满足时调用 B02a 隔离辅助，不改变参与者的创建/复用流程。
- 保留现有参与者和代次语义：保留 participants、creator/reuser、旧代次与新代次的身份/状态判断，不扩展为跨启动
  状态机。
- 保留 `completed`、`retained`、`createdByTask` 判断：成功提交、复用者提交、创建者/复用者失败等判定不变。
- 保留当前目录锁和条纹锁顺序：`ModDirectoryLock` 与 `PendingOptiFineMod.DIRECTORY_LOCKS` 的外层顺序不变，不在共享库
  写锁下反向获取目录锁。
- 保留 `finally` 中按键值移除已结束状态的语义：继续遵守 `failedRollbackRemovesStateSoFutureReuseCannotDeleteFile` 所保护的
  行为，清理失败后仍按键移除已结束的活动 `TARGET_STATES`，不得因清理失败而无限期保留已结束的活动状态。
- 保留恢复文件及其位置诊断：发生身份不符、恢复冲突或清理失败时保留隔离文件并报告其位置，不静默删除未知对象。
- 不覆盖安装主异常：清理/隔离失败不得替换原始安装异常，只能以 suppressed/结果信息附加报告。

### 16.3 独立后续候选（不属于 B02a/B02b 必做范围）

- 跨启动恢复记录持久化。
- 自动恢复扫描器。
- 后台文件回收器。
- 跨资源全局事务（共享库、版本目录、根 API/Mod 统一回滚）。
- 跨进程绝对互斥（文件锁/目录锁/别名与网络文件系统）。
- 修改共享库提交框架。

上述候选需另行立项与审核，不得在 B02a/B02b 中顺手实现；正式整合包非空 API 的外层事务合同仍按第 12 节与 B03
单独决策。

## 17. B03 设计建议

### 17.1 候选发布策略

以下均为 `[拟议行为]`，不修改生产：

1. 已有同名普通文件且内容相同：只复用，不取得删除权（E02-B/E03-B 当前行为可保留）。
2. 已有同名普通文件但内容不同：拒绝覆盖，保留已有用户文件（D02 待人工批准）。
3. 目标为目录、符号链接、悬空链接或其他非普通对象：拒绝发布，不跟随、不替换非普通对象。
4. 版本提交前对根目标执行 `NOFOLLOW_LINKS` 检查（目标类型、fileKey/身份、内容摘要、父目录类型），同时作为只读冲突预检。
5. 根 API 正式发布前再次执行 `NOFOLLOW_LINKS` 检查，不能只依赖版本提交前的预检结果。
6. 不能用跟随链接的 `Files.exists` 判断目标缺失；目标为悬空符号链接时必须按非普通对象拒绝，不得按“不存在”处理。
7. 同内容符号链接也不得作为普通文件复用；当前 E02-I/E03-I 保留链接并依赖外部文件，不符合候选策略。
8. 根 API 与实例 API 应保持独立文件身份，不将实例 jar 硬链接到根目录，也不得因预置悬空链接生效而使根路径指向实例
   文件（当前 E02-J/E03-J 为 `sameFile=true`，不符合候选策略）。
9. 目标不存在时使用“只创建、不覆盖”的原子发布；目标出现竞态时转冲突而不是覆盖。
10. 预检无法消除提交期间发生的路径替换；正式发布前仍需再次检查并采用不覆盖协议。
11. 无法在当前平台/文件系统保证不覆盖发布时明确失败，给出可读错误，不静默降级为 `REPLACE_EXISTING`。
12. `apiVersion == null` 时不下载 API、不创建根 `mods` 目录/文件。
13. API 发布与 R7 的 `ModDirectoryLock` 协调：同一规范化根 `mods` 的 API 发布、普通下载、更新、启停和 OptiFine 共享发布
    使用同一目录锁或明确的无覆盖原子创建协议；共享库写锁不能替代 Mod 目录锁。
14. 共享库写锁与 `ModDirectoryLock` 必须遵循既有获取顺序（`InstanceInstallLock` → `ModDirectoryLock` →
    `SharedLibraryTransaction` 写锁 → `PendingOptiFineMod` 条纹锁），禁止直接反向嵌套。
15. 根 API 复制失败后的版本目录补偿删除必须明确为尽力而为并报告失败；不得把“最终目录不存在”解释为版本目录从未提交。
16. 外层事务负责哪些文件：版本目录、共享库、根 API 分别列出责任方；外层失败时根 API 要么回滚、要么在发布前拒绝该组合。
17. API 下载/复制前后保持完整性验证与失败清理；复制失败清理临时文件失败必须保留诊断，不能掩盖主异常。

### 17.2 平台评估（全部待真实平台验证）

| 平台/文件系统 | 评估 | 状态 |
|---|---|---|
| 当前 Linux 临时文件系统（本次实验） | 当前 `AtomicFiles.createOnly` 对普通文件可用；`copyReplacing` 会替换普通文件和符号链接，目录失败后共享库已提交；`Files.isRegularFile` 跟随链接 | `[已实测复现]`（仅当前 Linux 临时目录/文件系统） |
| Linux ext4/xfs/btrfs 等常见文件系统 | `ATOMIC_MOVE`、`Files.move` 不覆盖语义、fileKey/硬链接能力需逐项验证；不能从当前临时目录外推 | `[尚未验证]` |
| Windows NTFS | `ATOMIC_MOVE`/`REPLACE_EXISTING`、符号链接/目录联接、打开句柄共享删除、ACL 与文件身份行为需实机验证；当前无 Windows 结果 | `[尚未验证]` |
| FAT32/exFAT | 通常无硬链接、无 POSIX 权限，原子移动/文件身份和符号链接能力有限；需实机/介质验证 | `[尚未验证]` |
| SMB/NFS | 远程重命名、文件锁、fileKey/所有权和并发可见性依赖服务器实现；不能假设本地锁或 `ATOMIC_MOVE` 语义 | `[尚未验证]` |
| 无硬链接权限的平台 | 现有下载/更新/启停有保守身份路径，但能力边界与恢复资料策略未完整验证；B03 不应依赖硬链接作为唯一安全手段 | `[尚未验证]` |

### 17.3 待人工决策

| 编号 | 待决策问题 | 可选影响 | 当前状态 |
|---|---|---|---|
| D01 | 是否允许 OptiFine 回滚期间原路径短暂空缺（B02a 的隔离移动方案） | 若不允许，需要不同的锁/文件系统原子方案；若允许，需定义读取可见性和恢复冲突规则 | 未批准，禁止按已批准实施 `[拟议行为]` |
| D02 | 是否批准 API 同名异内容拒绝安装（B03 策略） | 拒绝可保护用户文件但会改变已有兼容行为；需确认 UI 错误文案与兼容调用方预期 | 未批准 `[拟议行为]` |
| D03 | 无法保证不覆盖发布时是否安全失败 | 失败最安全但可能降低旧平台/旧文件系统可用性；需确定回退与错误提示合同 | 未批准 `[拟议行为]` |

## 18. 待人工决策及剩余风险

### 18.1 已治理与未治理边界

- R7 已治理同 JVM 下普通 MOD 下载、实例更新、启停与 OptiFine NONE 共享发布的目录提交阶段，具备真实竞争测试和
  `OptiFineSharedModConcurrencyTest`/`SharedModDirectoryConcurrencyTest` 证据；不能描述成“完全未治理” `[已有测试证明]`。
- R7 不等于全仓共享文件事务：Fabric/Quilt API 根发布、外层 staged API、OptiFine 最终删除窗口、外部进程/平台别名、
  根 API 事务回滚仍是后续阶段职责；API 根同内容符号链接复用或悬空链接生效可使根路径与外部/实例文件成为同一身份
  （E02-I/J、E03-I/J）`[已实测复现]/[源码静态推断]`。
- `ModDirectoryLock` 只保证同 JVM 规范化路径互斥；跨进程、符号链接/挂载点/大小写别名、SMB/NFS 与 Windows
  原生语义仍未验证 `[尚未验证]`。

### 18.2 风险登记

| 风险 | 证据/分类 | 影响 | 建议处理阶段 |
|---|---|---|---|
| OptiFine 最终身份检查后替换窗口误删外来文件/目录/符号链接 | E01-B/C/D/E/F `[已实测复现]` | 用户文件/外来对象被删除，保存的原文件需人工恢复 | B02a（先隔离再复核删除） |
| Fabric/Quilt API 同名异内容静默覆盖 | E02-C/D、E03-C/D `[已实测复现]` | 用户已有 `fabric-api.jar`/`quilted-fabric-api.jar` 被覆盖 | B03（拒绝或人工决策 D02） |
| API 根目录、符号链接、悬空链接处理 | E02-E/F/G/I/J、E03-E/F/G/I/J、T01/T02 `[已实测复现]` | 目录失败时版本目录先提交再尽力补偿删除、共享库已 commit；不同内容/始终悬空链接被替换，外部目标未改；同内容外部链接被复用依赖外部文件；悬空链接提交后生效使 root/instance `sameFile=true`，均不符合“非普通拒绝/独立身份” | B03（NOFOLLOW 双检、非普通拒绝、同内容链接不复用、失败回滚合同） |
| API 根符号链接复用导致根/实例或外部文件同一身份 | E02-I/J、E03-I/J `[已实测复现]` | 根路径不是独立文件，外部文件变更可影响根 API；悬空链接使根与实例为同一物理文件 | B03（版本提交前及正式发布前 `NOFOLLOW_LINKS` 检查、独立文件身份） |
| 根 API 不在 `ModDirectoryLock` 内 | `ProfileLoaderInstaller.java:412-419` 无目录锁 `[源码静态推断]`；E02/E03 行为 `[已实测复现]` | 与普通下载/更新/启停/OptiFine/另一 API 并发时可交叉替换或覆盖 | B03（目录锁协调/安全发布） |
| staged 非空 API 外层事务回滚后根 API/直接版本目录残留 | 隔离 `LoaderSnapshotTest` 探针 `[已实测复现]`；正式 Modpack mapper API 空 `[源码静态推断]` | 外层失败后留下版本目录/root API，资源不一致 | B03/独立后续跨资源事务；B02b 不承担 API 根发布；正式 mapper 保持空 API 约束 |
| 共享库 commit 后根 API 复制失败：版本目录曾提交但补偿删除后最终可能不存在；共享库保留、根 API 未发布 | `OptiFineInstallerCommitTest`、E02-E/E03-E、T01/T02/T03 `[已有测试证明]/[已实测复现]/[源码静态推断]` | 部分成功状态需要手工修复或幂等重试；补偿删除是尽力而为，共享库不是可回滚整体 | B03 明确恢复/报告策略；跨资源全局事务属独立后续候选 |
| fileKey 不可用、硬链接不可用、创建/修改时间碰撞 | `FileIdentity.matchesAfterMove`（`PendingOptiFineMod.java:446-456`）、相关条件跳过 `[尚未验证]` | 身份识别可能退化或保守失败，无法证明对象唯一性 | B02a/B03 平台能力合同与恢复资料 |
| 跨进程、符号链接/挂载点/大小写别名与 SMB/NFS/Windows | R7 审计与本次仅 Linux 实验 `[尚未验证]` | 不能保证外部进程或别名路径下互斥 | 后续平台验证/人工决策，不在 B01 修改 |
| ExternalLoaderInstaller 间接复制 installer 输出中的版本 `mods` | `ExternalLoaderInstaller.java:463-588`、`LoaderInstallFiles.java:54` `[源码静态推断]` | 外部 installer 若输出 `mods`，可绕过根目录锁进入最终版本目录 | 后续验证真实 Forge/NeoForge 输出并纳入版本 staging 审计 |
| 失败清理异常被 `PendingOptiFineMod.close` 日志化并移除 `TARGET_STATES` | `failedRollbackRemovesState...`、`PendingOptiFineMod.java:335-352` `[已有测试证明]` | 清理失败不可从返回值观察，恢复文件缺少统一报告 | B02b 保留隔离恢复文件与位置诊断；活动状态仍按键移除，不无限期保留 |
| 无真实 Windows/macOS/平台安装器 smoke | 未运行 `[尚未验证]` | FAT/exFAT/SMB/NFS/符号链接/文件锁语义未知 | 后续平台验证；不在本轮声称已覆盖 |

## 19. 测试结果与平台限制

### 19.1 正式仓库定向回归

命令使用 `--rerun`，不把缓存/UP-TO-DATE 计为执行：

```text
./gradlew --configure-on-demand :CAMLBackend:test --rerun \
  --tests '*PendingOptiFineModTest' --tests '*OptiFineInstallerCommitTest' \
  --tests '*OptiFineSharedModConcurrencyTest' --tests '*FabricInstallerTest' \
  --tests '*QuiltInstallerTest' --tests '*LoaderSnapshotTest' --tests '*ModpackInstallerTest' \
  --tests '*ModDirectoryLockTest' --tests '*ModResourceLockIntegrationTest' \
  --tests '*SharedModDirectoryConcurrencyTest'
```

实际结果（XML 保留 `/tmp/b01-directed/`）：

| 测试类 | tests | passed | skipped | failures | errors |
|---|---:|---:|---:|---:|---:|
| `PendingOptiFineModTest` | 28 | 28 | 0 | 0 | 0 |
| `OptiFineInstallerCommitTest` | 7 | 7 | 0 | 0 | 0 |
| `OptiFineSharedModConcurrencyTest` | 30 | 30 | 0 | 0 | 0 |
| `FabricInstallerTest` | 4 | 4 | 0 | 0 | 0 |
| `QuiltInstallerTest` | 4 | 4 | 0 | 0 | 0 |
| `LoaderSnapshotTest` | 7 | 7 | 0 | 0 | 0 |
| `ModpackInstallerTest` | 28 | 28 | 0 | 0 | 0 |
| `ModDirectoryLockTest` | 20 | 20 | 0 | 0 | 0 |
| `ModResourceLockIntegrationTest` | 3 | 3 | 0 | 0 | 0 |
| `SharedModDirectoryConcurrencyTest` | 36 | 36 | 0 | 0 | 0 |
| **合计** | **167** | **167** | **0** | **0** | **0** |

### 19.2 正式仓库全量回归

执行 `./gradlew test --continue --rerun-tasks`（34 actionable tasks 全部实际执行；XML 保留 `/tmp/b01-full-evidence/`）：

| 模块 | suites | tests | passed | skipped | failures | errors |
|---|---:|---:|---:|---:|---:|---:|
| `CAMLBackend` | 195 | 2596 | 2529 | 67 | 0 | 0 |
| `CAMLFront` | 76 | 663 | 663 | 0 | 0 | 0 |
| `CAMLLanguage` | 2 | 4 | 4 | 0 | 0 | 0 |
| `CAMLUI` | 1 | 1 | 1 | 0 | 0 | 0 |
| **合计** | **274** | **3264** | **3197** | **67** | **0** | **0** |

67 项跳过均为既有平台条件，不是本轮新增跳过：`ModDownloadTransactionTest` 49 项、`ModToggleTransactionTest` 16 项、
`ModStateMigrationCollectorTest` 2 项；原因分别是 fileKey 不可用环境/身份条件、fileKey 不可用路径条件与大小写不敏感
`Path` 语义条件。`git` 工作区只允许新增本文件；全量代码测试没有以文档变更替代执行。

### 19.3 隔离实验结果统计

| 实验 | 测试/断言 | 结果 | 证据文件 |
|---|---|---|---|
| E01-A–F 最终删除窗口（正常对照） | 1 test | 1 passed / 0 skipped / 0 failures / 0 errors | `/tmp/b01-evidence/e01-normal.xml`、`/tmp/b01-evidence/e01-results.txt` |
| E02-A/B/E/F/G/H 正常对照 | 1 test | 1 passed / 0 skipped / 0 failures / 0 errors | `/tmp/b01-evidence/e02-normal.xml`、`e02-normal.txt` |
| E02-C/D 已有用户文件保护预期断言 | 1 test（2 条预期断言） | 1 failed / 0 errors（两条 `rootContentPreserved` 失败，C/D 均被覆盖） | `/tmp/b01-evidence/e02-protection.xml`、`e02-protection.txt` |
| E03-A/B/E/F/G/H 正常对照 | 1 test | 1 passed / 0 skipped / 0 failures / 0 errors | `/tmp/b01-evidence/e03-normal.xml`、`e03-normal.txt` |
| E03-C/D 已有用户文件保护预期断言 | 1 test（2 条预期断言） | 1 failed / 0 errors（两条 `rootContentPreserved` 失败，C/D 均被覆盖） | `/tmp/b01-evidence/e03-protection.xml`、`e03-protection.txt` |
| 辅助：直接 staged Fabric 非空 API + 外层事务回滚 | 1 test | 1 failed / 0 errors（临时断言发现 `mods/fabric-api.jar` 与 `versions/fabric-staged` 均残留；预期失败证据） | `/tmp/b01-evidence/outer-rollback.xml` |

隔离实验均在仓库外副本编译并执行；没有通过撤掉 `matchesCreatedFile` 或其他保护逻辑制造失败。E02/E03 的 C/D 失败是
针对“已有用户文件应保留”的预期保护断言，正常对照另计 `[已实测复现]`。

### 19.4 静态与平台检查

- B01 初始审计时新增文档 UTF-8、无 BOM、无 NUL、无尾随空白、末尾换行；正式仓库 `git diff --check` 通过。
- B01 初始审计时正式仓库 `git status --short --untracked-files=all` 仅显示新增 `design/shared-mod-file-audit.md`；`src/main`、`src/test`、
  Gradle、CI、语言资源及其他设计文档 diff 为空。
- 本机验证平台：Linux x86_64，JDK 25.0.5.1；符号链接、真实 fileKey 和硬链接能力可用。未验证 Windows/macOS、
  FAT32/exFAT、SMB/NFS、无硬链接权限、跨进程共享根 `mods`、真实 Minecraft 客户端/游戏目录、真实 Forge/NeoForge
  installer 输出和远端 CI。所有未验证项在上文均已用 `[尚未验证]` 标注。
- 仓库外临时实验副本 `/tmp/caml-b01.abDEXU` 已删除；仅保留 `/tmp/b01-evidence/` 的隔离实验文本与 XML 摘要，
  正式仓库无临时测试代码或生产故障注入残留。

### 19.5 B01-R1 复核结果

#### 19.5.1 正式仓库定向回归

命令（`--rerun`，不把缓存计入执行）：

```text
./gradlew --configure-on-demand :CAMLBackend:test --rerun \
  --tests '*PendingOptiFineModTest' \
  --tests '*OptiFineInstallerCommitTest' \
  --tests '*FabricInstallerTest' \
  --tests '*QuiltInstallerTest' \
  --tests '*LoaderSnapshotTest' \
  --tests '*ModpackInstallerTest'
```

结果（XML 保存 `/tmp/b01r1-evidence/formal-directed-xml/`）：

| 测试类 | tests | passed | skipped | failures | errors |
|---|---:|---:|---:|---:|---:|
| `PendingOptiFineModTest` | 28 | 28 | 0 | 0 | 0 |
| `OptiFineInstallerCommitTest` | 7 | 7 | 0 | 0 | 0 |
| `FabricInstallerTest` | 4 | 4 | 0 | 0 | 0 |
| `QuiltInstallerTest` | 4 | 4 | 0 | 0 | 0 |
| `LoaderSnapshotTest` | 7 | 7 | 0 | 0 | 0 |
| `ModpackInstallerTest` | 28 | 28 | 0 | 0 | 0 |
| **合计** | **78** | **78** | **0** | **0** | **0** |

#### 19.5.2 正式仓库全量回归与缓存状态

执行 `./gradlew test --continue`（输出保存 `/tmp/b01r1-evidence/formal-full-output.txt`，
XML 保存 `/tmp/b01r1-evidence/formal-full-xml/`）。Gradle 输出为 `34 actionable tasks: 4 executed, 30 up-to-date`：
本轮实际执行测试任务的只有 `CAMLBackend:test`；`CAMLFront:test`、`CAMLLanguage:test`、`CAMLUI:test` 为
`UP-TO-DATE`（缓存命中，不计入本轮实际执行数量，仅列其现有 XML 统计以供核对）。没有任何测试任务为
`FROM-CACHE`。

| 模块 | 本轮执行状态 | suites | tests | passed | skipped | failures | errors |
|---|---|---:|---:|---:|---:|---:|---:|
| `CAMLBackend` | 实际执行 | 195 | 2596 | 2529 | 67 | 0 | 0 |
| `CAMLFront` | UP-TO-DATE（不计实际执行） | 76 | 663 | 663 | 0 | 0 | 0 |
| `CAMLLanguage` | UP-TO-DATE（不计实际执行） | 2 | 4 | 4 | 0 | 0 | 0 |
| `CAMLUI` | UP-TO-DATE（不计实际执行） | 1 | 1 | 1 | 0 | 0 | 0 |
| **XML 合计** | 仅后端实际执行 | **274** | **3264** | **3197** | **67** | **0** | **0** |

- 本轮实际执行（后端）：2596 tests / 2529 passed / 67 skipped / 0 failures / 0 errors；skipped 不计入 passed。
- 67 项跳过原因逐项核对自 XML：`ModDownloadTransactionTest` 49 项（40 项要求目标/暂存目录/暂存文件 fileKey 均不可用
  的环境 E；6 项因平台提供 fileKey、缺失路径需故障注入；2 项要求目标 fileKey 缺失且身份链接 fileKey 可用；1 项要求
  暂存文件 fileKey 不可用）；`ModToggleTransactionTest` 16 项（平台提供文件标识，fileKey 不可用路径需故障注入）；
  `ModStateMigrationCollectorTest` 2 项（平台不具备大小写不敏感 `Path` 相等语义）。均为既有平台条件跳过，无新增跳过。
- 本阶段只有本文件文档修改；正式仓库生产/测试源码、Gradle、CI、语言资源和其他设计文档均未修改。

#### 19.5.3 隔离实验统计

| 实验 | 测试数 | 结果 | 证据 |
|---|---:|---|---|
| B01-R1 T01/T02 插桩观测（Fabric/Quilt 各 1） | 2 | 2 passed / 0 skipped / 0 failures / 0 errors | `/tmp/b01r1-evidence/instrumented-xml/`、`instrumented-observations.txt`、`instrumented-t01-t02-final.txt` |
| B01-R1 未插桩重跑 T01/T02/T05/T06/T07/T08（Fabric 3、Quilt 3） | 6 | 6 passed / 0 skipped / 0 failures / 0 errors | `/tmp/b01r1-evidence/uninstrumented-xml/`、`t01-t02-final.txt`、`e02-links.txt`、`e03-links.txt` |
| B01-R1 T03 清理失败语义 | 0（只读源码检查） | 未做权限故障注入；`[源码静态推断]` | `ProfileLoaderInstaller.java:166-181`、`:409-426` |
| B01-R1 T10 符号链接能力探针 | 4 个链接实验 | 探针成功，全部实际执行，0 skipped | 同 `uninstrumented-xml/` |

隔离副本为 `/tmp/caml-b01r1.eFtY2C`，实验完成后已删除；仅保留 `/tmp/b01r1-evidence/` 证据。正式仓库没有临时
测试代码、生产插桩或故障注入残留。

#### 19.5.4 B01-R1 静态与工作区检查

- `git status --short --untracked-files=all` 仅显示 `M design/shared-mod-file-audit.md`；没有新增文件、未跟踪测试或
  其他文档修改。
- `git diff -- CAMLFront/src/main CAMLBackend/src/main CAMLUI/src/main CAMLLanguage/src/main` 为空，生产代码零修改。
- `git diff --check` 通过；本文件 UTF-8、无 BOM、无 NUL、无尾随空白、末尾有换行。
- 仓库外隔离副本 `/tmp/caml-b01r1.eFtY2C` 已删除；保留 `/tmp/b01r1-evidence/` 的实验文本、XML 与插桩观测文件。
