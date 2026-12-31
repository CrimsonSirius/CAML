# Mod 禁用状态持久化身份、目录隔离与历史兼容审计

> 最后核对：2026-12-22。
> 审计基线：`943da5a3705455e977e2cb6d4ab23ec702b1b0d5`（PR #333）。
> 本文是 A03-R6a 纯审计记录，不代表修复已经实现；R6b 仅给出建议范围。

> 当前状态索引：本文第 1–12 节保留 R6a 历史实验、基线和原始结论；R6b 实际落地后的对照见
> [R6b 实际落地结果与剩余边界](#r6b-实际落地结果与剩余边界)，正式实现说明见
> [architecture.md](architecture.md#目录级-mod-状态身份)。

## 1. 审计基线和环境

- 仓库基线：`943da5a3705455e977e2cb6d4ab23ec702b1b0d5`；正式工作区除本文新增外无改动。
- 环境：Linux `7.3.9-zen1-1-zen` x86_64，OpenJDK/GraalVM `25.0.5.1`，Gradle wrapper `9.8.2`。
- 复现实验只使用仓库外临时目录、真实编译后的 `CAMLBackend` 类和本地回环 HTTP 服务；未访问真实游戏目录、真实用户设置、Modrinth、CurseForge 或公网。
- 临时实验根目录使用 `/tmp/caml-r6a-work-*`，实验结束后已删除（`WORK_CLEANED=true`）。
- 本阶段禁止开始 R6b、R7、A04；未改动生产代码、正式测试、语言资源或设置格式。

## 2. 当前 Mod 状态数据模型

### 2.1 内存与业务模型

| 类型 | 当前字段/语义 | 位置 |
|---|---|---|
| `InstanceMod` | `fileName` 不含 `.disabled` 后缀；`enabled` 表示未禁用 | `CAMLBackend/.../instance/content/InstanceMod.java:11` |
| `InstanceDetails` | `versionDirectory`、`gameDataDirectory`、`modsDirectory` 与扫描结果 | `CAMLBackend/.../instance/content/InstanceDetails.java:19-34` |
| `ContentInstallTarget` | 规范化绝对 `gameDirectory`、trim 后非空 `instanceId`、`isolationMode` | `CAMLFront/.../download/ContentInstallTarget.java:11-25` |
| `ModUpdateRequest` | `ContentInstallTarget target`、`currentFileName`、`latestFile` | `CAMLFront/.../download/ModUpdateRequest.java:10-22` |
| `ModUpdateKey` | 当前为 `(ContentInstallTarget, currentFileName)`，用于更新活动/提交去重 | `CAMLFront/.../download/ContentDownloadViewModel.java:441` |

`ContentInstallTarget` 是页面冻结的业务安装目标；后端只通过原始字段接收它，没有同名后端类型。
`ContentDownloadViewModel` 用 `ModUpdateKey` 维护 `activeModUpdates`、`submittingModUpdates` 和
`modUpdateGenerations`（`ContentDownloadViewModel.java:44-47`）。

### 2.2 实际 Mod 目录模型

- `InstancePaths` 将 `gameDirectory` 规范化为绝对路径并归一化 `..`，版本目录固定为
  `gameDirectory/versions/<instanceId>`（`CAMLBackend/.../instance/name/InstancePaths.java:15-19,42-44`）。
- `InstanceLayout.gameDataDirectory(configuredMode)` 调用
  `GameDataLayout.resolveForInstance(...)`；`GameDataLayout.effectiveIsolation` 在版本目录存在
  `.caml-modpack.json` 时强制 `FULL`，否则使用配置模式（`InstanceLayout.java:44-50`、
  `GameDataLayout.java:16-37`）。`FULL` 返回版本目录，`NONE` 返回游戏根目录（`GameDataLayout.java:47-55`）。
- 实际 Mod 目录是 `dataDirectory.resolve("mods")`（`InstanceInspector.java:35-40`）；整合包即使调用方传
  `NONE` 也解析到版本目录。
- `InstanceInstallLock` 的锁身份是规范化 `gameDirectory` 下拼接 `instanceId` 后再 SHA-256
  （`InstanceInstallLock.java:51-57,101-102`），不是实际 Mod 目录。

### 2.3 持久化身份

- 配置属性名：`disabledMods`（`SettingsSchema.java:58`）。
- 存储结构：`Map<instanceKey, List<baseFileName>>`，实例键不包含隔离模式、实际数据目录或
  Mod 目录（`SettingsCodec.java:109-127`）。
- `instanceKey` 的输入只有规范化游戏目录和实例 ID：`normalizedGameDirectory + "\n" + instanceId`，
  经 UTF-8 后使用 URL-safe Base64、无填充编码（`SettingsCodec.java:121-127`）。
- `ModStateSettingsRepository` 通过 `SettingsService` 读写该属性
  （`SettingsService.java:237-251`、`ModStateSettingsRepository.java:21-44`）。

## 3. 配置文件实际存储格式

`SettingsStore` 固定读写 `dataDirectory/settings.properties`，加载使用 `Properties.load`，写入使用
`Properties.store` 后经 `AtomicFiles.writeBytes` 原子替换（`SettingsStore.java:26-83`）。

在仓库外临时目录使用 `SettingsService` 对虚构游戏目录和实例 A、B 调用：

```text
setModDisabled(<tmp>/game/../game, "A", "old.jar", true)
setModDisabled(<tmp>/game/../game, "B", "old.jar", true)
```

实测 `settings.properties` 中 `disabledMods` 的完整逻辑值为：

```text
disabledMods={"<keyA>":["old.jar"],"<keyB>":["old.jar"]}
```

解码后的结构：

```text
<tmp>/format/game\nA  ->  ["old.jar"]
<tmp>/format/game\nB  ->  ["old.jar"]
```

结论：

1. `disabledMods` 的值是 JSON 对象：键为字符串实例键，值为字符串数组（基础文件名，不含
   `.disabled`）。
2. `instanceKey` 的输入是规范化绝对游戏目录 + `\n` + 实例 ID；实测传入 `game/../game` 后键中
   目录已归一化为规范化绝对路径。
3. 实例名参与键生成；A、B 为两个不同键。`SettingsCodec.instanceKey` 本身只拼接传入字符串
   （`SettingsCodec.java:124`），不自行 trim；`BackendInstances` 调用前通过
   `InstanceNameRules.validate` trim 并校验（`InstanceNameRules.java:18-39`）。
4. 隔离模式不参与键生成；切换 `versionIsolation` 后 `disabledMods(game, "A")` 仍返回 `[old.jar]`。
5. 编码方式为 `Base64.getUrlEncoder().withoutPadding()`，字符集 UTF-8（`SettingsCodec.java:124-126`）。
6. 配置中没有实际 `mods` 目录，也没有 `FULL`/`NONE` 字段；只有游戏目录和实例 ID。
7. 最后一项记录删除时，空文件列表从 `states` 删除，`states` 为空后执行
   `properties.remove("disabledMods")`（`SettingsCodec.java:58-67`）。实测删除 A、B 两项后
   `settings.properties` 中不再存在 `disabledMods`，读取结果为 `[]`。
8. JSON 解析异常在 `parseDisabledMods` 内被 `catch (RuntimeException)` 吞掉并返回空
   `LinkedHashMap`（`SettingsCodec.java:109-119`）；`disabledMods` 读取会过滤 null 列表元素
   （`ModStateSettingsRepository.java:22-25`），但列表本身为 `null` 时会在 `.stream()` 处抛 NPE，
   详见 T12。

### 3.1 `instanceKey` 与账号绑定

`SettingsCodec.instanceKey` 的全部生产使用位置：

- `AccountSettingsRepository.java:41`：`instanceAccountId` 读取账号绑定键。
- `AccountSettingsRepository.java:50`：`setInstanceAccountId` 写入账号绑定键。
- `AccountSettingsRepository.java:109`：`moveInstanceAccountBindings` 读取旧目录绑定。
- `AccountSettingsRepository.java:113`：`moveInstanceAccountBindings` 写入新目录绑定。
- `ModStateSettingsRepository.java:25`：Mod 禁用状态读取。
- `SettingsCodec.java:47`：Mod 禁用状态写入。

另外 `SettingsCodec.decodeBinding`（`SettingsCodec.java:70-90`）按同一 Base64URL 格式解析账号绑定键。
临时探针验证：同一游戏目录/实例下，`instanceAccounts` 与 `disabledMods` 的键完全相等。

**结论：未来 Mod 状态迁移不得修改 `SettingsCodec.instanceKey` 的编码规则或输入组成，不得破坏
`instanceAccounts` 的实例账号绑定。**

## 4. 生产调用链

### 4.1 扫描详情

```text
ManageInstancesView.loadInstance (ManageInstancesView.java:151-201)
  -> HomeViewModel.inspectInstance (HomeViewModel.java:256-260)
  -> InstanceContentViewModel.inspectInstance (InstanceContentViewModel.java:28-37)
  -> BackendInstances.inspectInstance(Path, String) (BackendInstances.java:191-194)
     -> configuredIsolation()
     -> inspectInstance(Path, String, VersionIsolationMode) (BackendInstances.java:196-201)
        -> SettingsService.disabledMods (SettingsService.java:237-239)
           -> ModStateSettingsRepository.disabledMods (ModStateSettingsRepository.java:21-25)
              -> SettingsCodec.parseDisabledMods (SettingsCodec.java:109-119)
              -> SettingsCodec.instanceKey (SettingsCodec.java:121-127)
        -> InstanceInspector.inspect (InstanceInspector.java:27-53)
           -> InstanceLayout.gameDataDirectory (InstanceLayout.java:48-50)
              -> GameDataLayout.resolveForInstance (GameDataLayout.java:30-37)
           -> scanMods (InstanceInspector.java:97-123)
```

`scanMods` 逐个读取 `modsDirectory` 下的普通文件：先识别文件名 `.disabled` 后缀，再以
`suffixDisabled || configuredDisabled.contains(baseName)` 决定 `enabled`（`InstanceInspector.java:104-115`）。
因此配置禁用集合是以实例为范围传入的，而不是以实际 `modsDirectory` 为范围。

### 4.2 启停 Mod

```text
ManageInstancesView.toggleMod (ManageInstancesView.java:702-731)
  -> HomeViewModel.setModDisabled(ContentInstallTarget, ...) (HomeViewModel.java:321-326)
  -> InstanceContentViewModel.setModDisabled(ContentInstallTarget, ...) (InstanceContentViewModel.java:170-184)
  -> BackendInstances.setModDisabled(..., VersionIsolationMode) (BackendInstances.java:256-268)
     -> InstanceInstallLock.acquire(gameDirectory, instance)
     -> setModDisabledLocked (BackendInstances.java:271-320)
        -> InstanceInspector.dataDirectory (InstanceInspector.java:58-62)
        -> ContentFileResolver.enabledPath/disabledPath/findDisabled (ContentFileResolver.java:35-69)
        -> AtomicFiles.createOnly (文件改名)
        -> SettingsService.setModDisabled (SettingsService.java:241-244)
           -> ModStateSettingsRepository.setModDisabled (ModStateSettingsRepository.java:29-34)
              -> SettingsCodec.updateModState (SettingsCodec.java:42-67)
```

旧四参数 `BackendInstances.setModDisabled(Path, String, String, boolean)` 在锁内读取一次
`configuredIsolation()` 后进入同一个 `setModDisabledLocked`（`BackendInstances.java:242-254`）。
`setModDisabledLocked` 在改名前检查启用/禁用文件是否同时存在（`BackendInstances.java:284-300`）；
`disabled` 与 `enabled` 均已为目标状态时也会写入设置（`:293-310`）；文件改名后设置写入失败时
尝试用 `AtomicFiles.createOnly(target, source)` 回滚（`:308-319`）。

### 4.3 更新 Mod

```text
ContentDownloadViewModel.startModUpdate (ContentDownloadViewModel.java:325-361)
  -> ModUpdateKey(request.target(), request.currentFileName()) (ContentDownloadViewModel.java:327,441)
  -> work 调用 BackendInstances.updateInstanceMod(..., isolationMode, ...) (ContentDownloadViewModel.java:344-352)
     -> BackendInstances.updateInstanceMod(Path, String, String, ModFile, VersionIsolationMode, ...)
        (BackendInstances.java:453-475)
        -> InstanceInstallLock.acquire(gameDirectory, instance)
        -> updateInstanceModLocked (BackendInstances.java:477-542)
           -> InstanceInspector.dataDirectory(..., isolationMode).resolve("mods")
              (BackendInstances.java:483-484)
           -> 计算 oldEnabled/oldDisabled/newEnabled/newDisabled 候选
              (BackendInstances.java:485-500)
           -> wasDisabled = configuredDisabled.contains(oldBase) || oldDisabledExisting != null
              (BackendInstances.java:507-508)
           -> downloadTo -> backupCandidates -> AtomicFiles.replace -> deleteOtherCandidates
              (BackendInstances.java:515-526)
           -> SettingsService.replaceModState (BackendInstances.java:527-528)
           -> 失败时 rollbackCandidates (BackendInstances.java:529-532)
```

`ModUpdateKey` 使用完整 `ContentInstallTarget`（含隔离模式）和旧文件名。两个 NONE 实例 A、B
虽指向同一个 `game/mods`，其 `ContentInstallTarget` 不同，因而得到不同 `ModUpdateKey`（R7 未修复）。
`modUpdateGenerations` 同样按完整 `ContentInstallTarget` 保存；`modUpdateGeneration(Path, String)`
把 NONE 与 FULL 两个目标的计数相加（`ContentDownloadViewModel.java:387-396`）。

旧五参数 `updateInstanceMod` 在实例锁内读取一次 `configuredIsolation()`（`BackendInstances.java:432-451`）；
显式七参数入口使用调用方 `isolationMode`（`:453-475`）。

### 4.4 查询更新与图标

- `checkInstanceModUpdates` 显式重载使用传入模式调用 `inspectInstance` 和两处
  `InstanceInspector.modFile`（`BackendInstances.java:384-430`，行 388、403-404、416-417）。
- `loadInstanceModIcon` 显式重载直接传给 `InstanceModIconService.load`（`BackendInstances.java:373-377`）；
  `InstanceModIconService.load` 再调用 `InstanceInspector.modFile`（`InstanceModIconService.java:29-35`）。
- `InstanceInspector.modFile` 解析 `dataDirectory.resolve("mods")` 后调用
  `ContentFileResolver.resolveModFile`（`InstanceInspector.java:91-95`）。

### 4.5 全仓扫描分类

扫描命令：

```text
git grep -nE 'disabledMods|DISABLED_MODS_KEY' -- '*.java'
git grep -nE 'setModDisabled|replaceModState|updateModState' -- '*.java'
git grep -nE 'instanceKey\(|parseDisabledMods' -- '*.java'
git grep -nE 'findDisabled|resolveModFile|disabledName' -- '*.java'
git grep -nE 'ContentInstallTarget|ModUpdateKey' -- '*.java'
```

#### A. `disabledMods` / `DISABLED_MODS_KEY`

| 分类 | 位置/方法 | 说明 |
|---|---|---|
| 生产读取 | `BackendInstances.inspectInstance` `BackendInstances.java:199` | 按游戏目录+实例读取后传给扫描器 |
| 生产读取 | `BackendInstances.updateInstanceModLocked` `BackendInstances.java:507` | 判断更新前是否禁用 |
| 生产读取 | `ModStateSettingsRepository.disabledMods` `ModStateSettingsRepository.java:21-25` | 通过实例键读取 |
| 生产读取 | `SettingsService.disabledMods` `SettingsService.java:237-239` | 公开门面转发 |
| 生产编解码 | `SettingsCodec.updateModState` `SettingsCodec.java:45-46,64-66` | 读取旧 JSON、写回或移除属性 |
| 生产定义 | `SettingsSchema.DISABLED_MODS_KEY` `SettingsSchema.java:58` | 属性名固定为 `disabledMods` |
| 测试断言/夹具 | `InstanceModToggleTest.java:36`、`InstanceModUpdateTest.java:73,269,352,425,455,485,519`、`SettingsServiceTest.java:566-572` | 验证读写和清理 |
| 前端生产 | 无直接访问 | 前端通过 `HomeViewModel`/`InstanceContentViewModel` 调 `BackendInstances` |

#### B. `setModDisabled` / `replaceModState` / `updateModState`

| 分类 | 位置/方法 | 说明 |
|---|---|---|
| 生产写入 | `BackendInstances.setModDisabled` `BackendInstances.java:242-268`、`setModDisabledLocked` `:271-320` | 文件改名后写设置 |
| 生产写入 | `BackendInstances.updateInstanceModLocked` `BackendInstances.java:527-528` | 成功提交后替换旧/新状态 |
| 生产写入 | `SettingsService.setModDisabled/replaceModState` `SettingsService.java:241-251` | 门面转发 |
| 生产写入 | `ModStateSettingsRepository.setModDisabled/replaceModState` `ModStateSettingsRepository.java:29-44` | `SettingsStore.update` |
| 生产编解码 | `SettingsCodec.updateModState` `SettingsCodec.java:42-67` | 集合增删与属性删除 |
| 前端入口 | `ManageInstancesView.toggleMod` `ManageInstancesView.java:702-731`（调用行 711） | 将当前行冻结目标传给控制器 |
| 前端转发 | `HomeViewModel.java:314-326`、`InstanceContentViewModel.java:154-184` | 显式目标/旧兼容入口 |
| 其他模块 | `CAMLLanguage/.../*Generator.java:479-701` | 仅 `operation.setModDisabled` 文案键，不是持久化调用 |
| 测试 | `InstanceContentLockTest.java:36`、`InstanceModToggleTest.java:28,38,55`、`InstanceModUpdateTest.java:63,254,312,474,691,698,705`、`SettingsServiceTest.java:563,570`、`ManageInstancesModUpdateTest.java:1687,1695,1700` | 锁、改名、更新、页面目标测试 |

#### C. `instanceKey(` / `parseDisabledMods`

| 分类 | 位置/方法 | 说明 |
|---|---|---|
| 账号绑定读取 | `AccountSettingsRepository.instanceAccountId` `AccountSettingsRepository.java:41` | 与 Mod 状态共用键格式 |
| 账号绑定写入 | `AccountSettingsRepository.setInstanceAccountId` `AccountSettingsRepository.java:50` | 不能修改共享编码 |
| 账号迁移读取/写入 | `AccountSettingsRepository.moveInstanceAccountBindings` `AccountSettingsRepository.java:109,113` | 目录迁移时依赖同一键 |
| 账号解码 | `SettingsCodec.decodeBinding` `SettingsCodec.java:70-90` | 解码键中最后一个 `\n` |
| Mod 状态读取 | `ModStateSettingsRepository.disabledMods` `ModStateSettingsRepository.java:22,25` | 读取失败列表 |
| Mod 状态编解码 | `SettingsCodec.updateModState` `SettingsCodec.java:45,47`；`parseDisabledMods` `:109-119`；`instanceKey` `:121-127` | 当前唯一 Mod 键生成器 |

#### D. `findDisabled` / `resolveModFile` / `disabledName`

| 分类 | 位置/方法 | 说明 |
|---|---|---|
| 生产工具 | `ContentFileResolver.disabledName` `ContentFileResolver.java:31-33` | 固定追加 `.disabled` |
| 生产工具 | `ContentFileResolver.disabledPath` `ContentFileResolver.java:39-41` | 生成规范禁用路径 |
| 生产工具 | `ContentFileResolver.findDisabled` `ContentFileResolver.java:46-69` | 兼容大小写后缀变体 |
| 生产工具 | `ContentFileResolver.resolveModFile` `ContentFileResolver.java:74-86` | 启用文件优先于禁用文件 |
| 生产调用 | `BackendInstances.setModDisabledLocked` `BackendInstances.java:282` | 启停查找禁用文件 |
| 生产调用 | `BackendInstances.setResourcePackDisabled` `BackendInstances.java:339` | 资源包同类逻辑（非本次 Mod 专项） |
| 生产调用 | `BackendInstances.updateInstanceModLocked` `BackendInstances.java:488,496` | 更新时决定旧/新目标后缀 |
| 生产调用 | `InstanceInspector.modFile` `InstanceInspector.java:94` | 图标/哈希/更新查文件 |
| 测试 | 无直接匹配 | 通过 `setModDisabled`、`inspectInstance`、更新测试间接覆盖 |

#### E. `ContentInstallTarget` / `ModUpdateKey`

| 分类 | 位置/方法 | 说明 |
|---|---|---|
| 生产类型定义 | `ContentInstallTarget.java:11-25`、`ModUpdateRequest.java:10-22` | 前端不可变业务目标/更新请求 |
| 生产构造 | `ModDetailView.java:465`、`ContentDetailViewModel.java:102,112,122,157`、`ContentDownloadViewModel.java:281,287,391,393`、`ManageInstancesView.java:217,257,288,291` | 选项/详情目标生成、查询与页面目标 |
| 生产页面 | `ManageInstancesView.java:56,671,770-794` | 页面冻结目标并用于查询/启停/图标/打开目录 |
| 生产去重 | `ContentDownloadViewModel.java:327,368,375,409,427,431,441` | 更新活动索引、提交重入与键 |
| 生产门面 | `HomeViewModel.java:276,308,322,343,369`、`InstanceContentViewModel.java:73,144,171,215`、`DownloadsViewModel.java:412,427` | 目标转发入口 |
| 测试 | 见 `ModDetailDownloadLifecycleTest.java:32,1546`、`ManageInstancesModUpdateTest.java:636,689,1354,1623-1626,1657,1677,1696,1725,1786`、`ContentInstallTargetTest.java:18-28`、`DownloadTaskIntegrationTest.java:1969`、`ManagedModUpdateTest.java:89,715`、`QueuedDownloadSnapshotTest.java:220` | 目标冻结/重入/契约测试 |

## 5. 磁盘文件与配置记录的优先级

当前没有统一的“文件后缀优先”或“配置优先”决策，而是几个路径各自使用不同规则：

| 操作 | 当前规则 | 位置 |
|---|---|---|
| 扫描 `enabled` | `suffixDisabled \|\| configuredDisabled.contains(baseName)`；任一方标记即禁用 | `InstanceInspector.java:107-115` |
| 查找真实文件 `modFile` | 先找启用文件，再找规范 `.disabled`，最后大小写不敏感查找 `.disabled` | `ContentFileResolver.java:74-86` |
| 启停 | 先检查启用/禁用文件同时存在则抛 `IOException`；已处于目标状态也写配置；改名后写配置失败则回滚改名 | `BackendInstances.java:284-320` |
| 更新 | `wasDisabled = 配置包含 oldBase \|\| oldDisabledExisting != null`；两者任一成立都写入 `new.jar.disabled` | `BackendInstances.java:507-509` |
| 更新后清理 | `deleteOtherCandidates` 删除除目标外的所有候选路径（含旧启用/旧禁用文件） | `BackendInstances.java:131-137,498-526` |

典型状态：

- 磁盘只有 `.disabled`：扫描禁用；更新保留禁用后缀并写入设置（T8）。
- 磁盘为 `.jar` 但配置记录禁用：扫描禁用；更新写入 `.disabled` 并替换设置（T7，历史兼容行为）。
- 同时存在 `.jar` 与 `.jar.disabled`：扫描得到两个同名 `InstanceMod`；启停抛错且不修改文件；更新删除两个旧文件并写入一个目标（T10）。
- 配置与磁盘后缀冲突时，当前实现没有“冲突”状态，也没有用户可见的冲突提示。

## 6. 目录隔离与资源身份矩阵

### 6.1 当前实际身份

```text
业务目标 ContentInstallTarget = (规范化游戏目录, trim 实例 ID, 显式隔离模式)
实际目录 = InstanceLayout.gameDataDirectory(effectiveIsolation).resolve("mods")
持久化禁用键 = instanceKey(gameDirectory, instanceId)
             = Base64URL(normalizedGameDirectory + "\n" + instanceId)
更新活动键 ModUpdateKey = (ContentInstallTarget, currentFileName)
```

`effectiveIsolation` 在整合包标记存在时强制 `FULL`（`GameDataLayout.java:21-28`）。
禁用持久化键不包含实际 `mods` 目录，也不包含隔离模式；它同时被账号绑定复用（见 3.1）。

### 6.2 矩阵

| 场景 | 实际物理 Mod 目录 | 当前禁用键 | 当前结果 | 正确资源身份应为 |
|---|---|---|---|---|
| 同游戏目录，A/NONE 与 B/NONE，同名文件 | 同一 `game/mods` | `...\nA` vs `...\nB` | 不同键，但物理同一文件；T3 互相污染 | `(modsDirectory, baseName)` 相同 |
| 同游戏目录，A/NONE 与 A/FULL，同名文件 | `game/mods` vs `versions/A/mods` | 均为 `...\nA` | 不同物理文件却共享记录；T1/T2 污染 | `(modsDirectory, baseName)` 不同 |
| 同游戏目录，A/FULL 与 B/FULL，同名文件 | `versions/A/mods` vs `versions/B/mods` | `...\nA` vs `...\nB` | 隔离正确（T4） | 不同 |
| 不同游戏目录，相同实例/文件名 | 不同根目录下目录 | 不同规范化路径 | 隔离正确 | 不同 |
| 同一 `mods` 目录，不同基础文件名 | 同一目录不同文件 | 同一键下不同字符串 | 基本正确；大小写/后缀变体需额外规范化 | 不同文件名 |
| 整合包标记 + 显式 NONE | 强制 `FULL`：`versions/A/mods` | 仍为 `...\nA` | 路径正确；`wasDisabled` 仍按实例键 | `(versions/A/mods, baseName)` |
| 符号链接/路径别名 | `toAbsolutePath().normalize()` 不解析 symlink | 可能不同 | 同一物理目录可能被拆成不同键 | 真实路径或稳定资源标识 |
| Windows 大小写不敏感文件名 | 同目录 | 字符串比较区分大小写 | 可能出现配置与磁盘后缀大小写不匹配 | 平台无关的文件名规范化 |

`InstanceInstallLock` 只锁 `(gameDirectory, instanceId)`（`InstanceInstallLock.java:51-57`），因此两个
NONE 实例 A、B 并发操作同一物理文件时不会互斥；这是 R7/后续调度器必须关注的资源互斥问题。

## 7. R6 缺陷复现实验

### 7.1 实验方法

- 使用基线编译产物的 `CAMLBackend`、`InstanceInspector`、`ContentFileResolver`、`SettingsService`。
- 每次实验使用独立临时 `game` 和 `data` 目录；配置文件只存在于临时目录。
- 更新实验使用本地 `127.0.0.1` HTTP 服务、合法 SHA-1 的 `ModFile` 和显式 `DownloadCancellationToken`。
- 不访问公网；实验结束后删除临时目录。以下结果均来自本轮探针实际输出。

### 7.2 T1：NONE 禁用污染 FULL

构造 `game/mods/old.jar=root-old`、`game/versions/A/mods/old.jar=full-old`，全局 `FULL`；显式
`NONE` 禁用根目录：

```text
before.fullScan=[old.jar(enabled=true)]
afterRootToggle.root=[old.jar.disabled=root-old]
afterRootToggle.full=[old.jar=full-old]
afterRootToggle.disabledMods=[old.jar]
afterRootToggle.fullScan=[old.jar(enabled=false)]
afterRootToggle.configuredInspect=[old.jar(enabled=false)]
update.result=SUCCESS target=versions/A/mods/new.jar.disabled
afterUpdate.root=[old.jar.disabled=root-old]
afterUpdate.full=[new.jar.disabled=full-new]
afterUpdate.disabledMods=[new.jar]
```

结论：根目录禁用写入实例键 `A`，FULL 目录扫描直接把 `old.jar` 判为禁用；随后 FULL 更新落为
`new.jar.disabled`。同时，更新把该实例键替换成 `new.jar`，根目录仍留下物理 `old.jar.disabled`
但配置不再记录 `old.jar`，形成跨目录连带状态。

### 7.3 T2：FULL 禁用污染 NONE

同样两个文件，全局 `NONE`，显式 `FULL` 禁用版本目录：

```text
afterFullToggle.root=[old.jar=root-old]
afterFullToggle.full=[old.jar.disabled=full-old]
afterFullToggle.disabledMods=[old.jar]
afterFullToggle.noneScan=[old.jar(enabled=false)]
afterFullToggle.configuredInspect=[old.jar(enabled=false)]
update.result=SUCCESS target=mods/new.jar.disabled
afterUpdate.root=[new.jar.disabled=root-new]
```

结论：反向同样污染；根目录原本启用的 `old.jar` 被误判禁用，更新写入 `new.jar.disabled`。

### 7.4 T3：两个 NONE 实例共享同一物理文件

实例 A、B 均为 NONE，共用 `game/mods/old.jar`：

```text
afterADisable.disk=[old.jar.disabled=shared-old]
afterADisable.disabledModsA=[old.jar]
afterADisable.disabledModsB=[]
afterADisable.scanA=[old.jar(enabled=false)]
afterADisable.scanB=[old.jar(enabled=false)]
afterBEnable.disk=[old.jar=shared-old]
afterBEnable.disabledModsA=[old.jar]
afterBEnable.disabledModsB=[]
afterBEnable.scanA=[old.jar(enabled=false)]
afterBEnable.scanB=[old.jar(enabled=true)]
```

结论：A 禁用文件时 B 因物理后缀看到禁用；B 重新启用后磁盘变为启用文件，但 A 的旧配置记录
仍为 `[old.jar]`，A 继续看到禁用，B 看到启用。配置记录与物理后缀产生永久不一致。

### 7.5 T4：两个 FULL 实例独立

```text
afterADisable.aFiles=[old.jar.disabled=a-old]
afterADisable.bFiles=[old.jar=b-old]
afterADisable.disabledModsA=[old.jar]
afterADisable.disabledModsB=[]
afterADisable.scanA=[old.jar(enabled=false)]
afterADisable.scanB=[old.jar(enabled=true)]
```

结论：FULL 实例目录和实例键均独立，现有行为正确。

### 7.6 T5：禁用后同名更新

```text
afterDisable.files=[old.jar.disabled=old-same]
afterDisable.disabledMods=[old.jar]
update.result=SUCCESS target=versions/A/mods/old.jar.disabled
afterUpdate.files=[old.jar.disabled=new-same]
afterUpdate.disabledMods=[old.jar]
afterUpdate.scan=[old.jar(enabled=false)]
```

结论：同名更新保持禁用后缀和禁用记录；内容替换正确。

### 7.7 T6：禁用后异名更新

```text
afterDisable.files=[old.jar.disabled=old-different]
afterDisable.disabledMods=[old.jar]
update.result=SUCCESS target=versions/A/mods/new.jar.disabled
afterUpdate.files=[new.jar.disabled=new-different]
afterUpdate.disabledMods=[new.jar]
afterUpdate.scan=[new.jar(enabled=false)]
```

结论：旧文件删除，新禁用文件和记录替换为新文件名。

### 7.8 T7：磁盘启用但配置禁用

```text
before.files=[old.jar=disk-old]
before.disabledMods=[old.jar]
before.scan=[old.jar(enabled=false)]
update.result=SUCCESS target=versions/A/mods/new.jar.disabled
afterUpdate.files=[new.jar.disabled=config-disabled-new]
afterUpdate.disabledMods=[new.jar]
afterUpdate.scan=[new.jar(enabled=false)]
```

结论：这是当前兼容行为：配置单独禁用会覆盖磁盘 `.jar` 启用文件名；更新时会按旧禁用记录设为
禁用。R6b 不得静默删除这类历史配置。

### 7.9 T8：磁盘禁用但配置为空

```text
before.files=[old.jar.disabled=suffix-old]
before.disabledMods=[]
before.scan=[old.jar(enabled=false)]
update.result=SUCCESS target=versions/A/mods/new.jar.disabled
afterUpdate.files=[new.jar.disabled=suffix-disabled-new]
afterUpdate.disabledMods=[new.jar]
afterUpdate.scan=[new.jar(enabled=false)]
```

结论：扫描由后缀识别禁用；更新识别 `oldDisabledExisting` 后写入禁用新文件，并补写新文件名记录。

### 7.10 T9：大小写后缀

```text
before.files=[old.jar.DISABLED=upper-old]
before.resolve=versions/A/mods/old.jar.DISABLED
before.scan=[old.jar(enabled=false)]
afterEnable.files=[old.jar=upper-old]
afterEnable.disabledMods=[]
afterDisableAgain.files=[old.jar.disabled=upper-old]
afterDisableAgain.disabledMods=[old.jar]
```

结论：扫描和 `resolveModFile` 兼容 `.DISABLED`；启用后目标恢复为规范 `.jar`；再次禁用写规范小写
`.jar.disabled`，配置记录基础名。

### 7.11 T10：同时存在启用与禁用文件

```text
before.files=[old.jar=enabled-content, old.jar.disabled=disabled-content]
before.scan=[old.jar(enabled=false), old.jar(enabled=true)]
disable.result=IOException: 目标 Mod 文件已存在: .../old.jar.disabled
afterDisableAttempt.files=[old.jar=enabled-content, old.jar.disabled=disabled-content]
enable.result=IOException: 目标 Mod 文件已存在: .../old.jar
afterEnableAttempt.files=[old.jar=enabled-content, old.jar.disabled=disabled-content]
update.result=SUCCESS target=versions/A/mods/new.jar.disabled
afterUpdate.files=[new.jar.disabled=both-replaced-new]
afterUpdate.disabledMods=[new.jar]
```

结论：

- 扫描返回两个同名 `InstanceMod`（列表顺序不稳定），UI 以文件名为键会互相覆盖。
- 启停均抛 `IOException`，两个文件保持不变。
- 更新先备份候选，再 `deleteOtherCandidates`，最终把 `old.jar` 与 `old.jar.disabled` **两个旧文件
  都删除**，只留下 `new.jar.disabled`。这是当前更新链路的潜在数据丢失风险，必须在 R6b 前/中
  明确冲突处理策略。

### 7.12 T11：整合包强制 FULL

版本目录含 `.caml-modpack.json`，全局 `NONE`，显式 `NONE` 操作：

```text
effectiveIsolation=FULL
dataDirectoryForExplicitNone=versions/A
before.root=[old.jar=root-modpack-old]
before.version=[old.jar=version-modpack-old]
afterDisable.root=[old.jar=root-modpack-old]
afterDisable.version=[old.jar.disabled=version-modpack-old]
afterDisable.disabledMods=[old.jar]
afterDisable.configuredInspect=[old.jar(enabled=false)]
update.result=SUCCESS target=versions/A/mods/new.jar.disabled
afterUpdate.root=[old.jar=root-modpack-old]
afterUpdate.version=[new.jar.disabled=modpack-new]
afterUpdate.disabledMods=[new.jar]
```

结论：`GameDataLayout.effectiveIsolation` 强制 FULL，显式 NONE 实际操作和更新都落在版本目录；
根目录文件未受影响。禁用记录仍挂在 `(game, A)` 实例键上。

### 7.13 T12：历史配置损坏

每个用例使用独立 `data/settings.properties`，读取前先调用 `disabledMods(game, "A")`，随后调用
`setModDisabled(game, "A", "probe.jar", true)` 并读取原始 `disabledMods`：

| 用例 | 原始输入 | 读取结果 | 随后写入结果 | 写入后原始属性 |
|---|---|---|---|---|
| `disabledMods` 缺失 | `maxMemoryMb=2048` | `[]` | OK | 仅新键 `["probe.jar"]` |
| 空字符串 | `disabledMods=` | `[]` | OK | 仅新键 `["probe.jar"]` |
| 非法 JSON | `disabledMods={not-json` | `[]` | OK | 非法内容被覆盖为仅新键 |
| 空对象 | `disabledMods={}` | `[]` | OK | 仅新键 |
| 顶层 `null` | `disabledMods=null` | `[]` | OK | 仅新键 |
| 实例值为 `null` | `disabledMods={"<keyA>":null}` | `NullPointerException: Cannot invoke "java.util.List.stream()" because "files" is null` | `NullPointerException: Cannot invoke "java.util.Collection.size()" because "c" is null` | 原样保留 `{"<keyA>":null}` |
| 未知键 | `{"unknown-key":["foo.jar"]}` | `[]` | OK | 保留未知键并新增当前键 |
| 当前可解码历史键 | `{"<keyA>":["legacy.jar"]}` | `[legacy.jar]` | OK | 保留 `legacy.jar` 并追加 `probe.jar` |
| 未规范化历史键 | `{"<encoded(game/../game\\nA)>":["legacy.jar"]}` | `[]` | OK | 保留旧键并新增规范化键；旧键成为未知键 |

结论：

- 非法 JSON、空字符串、顶层 `null`、空对象都被视为空状态；下一次写入会覆盖原属性，不会保留原始
  损坏内容。
- 值为 `null` 的实例条目会在读取和写入两处抛 NPE，而不是按兼容路径处理。
- 未知键和可解码历史键在写入时保留并合并；未规范化路径的历史键不会被当前规范化键匹配。

## 8. 历史设置兼容性

以下答案针对 `disabledMods` 的历史记录；当前设置和当前文件内容只用于观察，不作为历史归属的
确凿证据。

1. **旧记录如何判断属于 NONE 还是 FULL？** 不可可靠推断。旧键只有规范化游戏目录和实例 ID，
   没有隔离模式、实际 `mods` 目录或写入时设置；当前 `versionIsolation` 不能证明写入时模式。
2. **两个目录均有同名文件时如何处理？** 不可可靠归属；必须保留旧记录并标记为未解决，不得复制到
   两个目录，不得自动重命名任一文件。
3. **两个目录都不存在文件时如何处理？** 不可可靠推断；保留原记录，不静默删除，不创建新目录或
   文件。
4. **已禁用文件后缀与配置冲突时如何处理？** 当前扫描是“后缀 OR 配置”；T7 配置单独禁用是现有
   兼容行为，T10 同时存在两个文件时启停失败、更新会删除两个文件。迁移不得把 T7 静默改成启用，
   也不得在迁移中把 T10 冲突文件复制或删除。
5. **历史仅配置禁用的用户如何兼容？** 必须保留旧记录和“配置禁用”语义；在显式迁移前不能仅凭
   磁盘 `.jar` 将其视为启用，也不能静默删除记录。
6. **是否需要新增独立配置键？** 建议新增独立键保存新作用域状态，保留旧 `disabledMods` 原样；
   不要把新语义写回旧键并改变 `instanceKey`。独立键也便于旧启动器忽略新状态而不破坏账号绑定。
7. **是否需要迁移版本标记？** 需要；单独的版本/标记键（例如 `modDisabledStateVersion` 的提议，
   尚未实现）可区分未迁移、部分迁移和已完成，避免每次启动重复迁移。
8. **迁移失败后如何保留原始记录？** 迁移前对 `settings.properties` 做可恢复快照；先验证新记录
   再原子写入新键，失败时保留旧键和备份；不得在失败路径删除旧键。
9. **如何避免重复迁移？** 使用迁移版本标记 + 确定性目标键；已存在目标键时幂等合并/跳过，不重复
   追加文件名。
10. **如何保证账号绑定键完全不变？** 保持 `SettingsCodec.instanceKey` 的 Base64URL/UTF-8/
    规范化路径 + `\n` + 实例 ID 算法不动；`AccountSettingsRepository` 的 41、50、109、113 行继续
    使用同一函数；新 Mod 键使用独立编码/属性，不触碰 `instanceAccounts`。
11. **新设置写入失败时如何回滚文件操作？** 现有 `setModDisabledLocked` 先改文件再写设置，设置写入
    失败时用 `AtomicFiles.createOnly(target, source)` 回滚（`BackendInstances.java:308-319`）；更新
    通过备份候选和 `rollbackCandidates` 回滚（`:522-532`）。R6b 必须保留并测试设置写入失败路径；
    文件系统与 `settings.properties` 不是跨文件原子事务，回滚失败会记录警告并留下不一致。
12. **旧版启动器重新打开配置时会发生什么？** 若新状态存入独立新键，旧启动器会忽略新键，只按
    旧 `disabledMods` 读取；若迁移删除旧记录，降级后会丢失禁用状态。若不删除旧键，旧启动器仍会
    保留旧的实例级语义和污染行为。该降级行为无法仅靠新键同时满足所有旧版本，必须在发布说明中
    明确。

### 8.1 明确不可可靠推断的字段

- 旧记录的隔离模式（无字段、无时间戳）。
- 旧记录对应的实际 `mods` 目录（键不保存）。
- 两个候选目录都存在同名文件时的归属。
- 两个候选目录都不存在文件时的归属。
- T7 配置禁用是否来自用户历史操作、旧版污染或手动迁移；无法从 JSON 区分。
- 文件被手动改名、目录被移动/复制后的历史归属；旧键只按当前规范化路径查找。
- 符号链接、Windows 大小写/路径别名造成的同一物理文件多个别名归属。

## 9. 三种候选修复方案

以下均为候选方案分析，**没有在本轮代码中实现**。

### 方案 A：以磁盘文件后缀为权威

- 规则：存在启用文件（`.jar`）优先认定启用，存在 `.disabled` 优先认定禁用；配置只在没有磁盘
  文件或显式兼容路径时参考。
- 优点：物理文件可见状态直接可见；对 T3 共享 NONE 文件和 T1/T2 后缀污染有帮助；实现改动可
  局限在扫描/读取。
- 风险：T7（磁盘启用但历史配置禁用）若直接忽略配置会静默把用户原本禁用的 Mod 启用；若仍让配置
  覆盖启用文件，则 T1/T2 污染仍在。T10 双文件没有唯一后缀答案。
- 结论：可作为“物理状态优先”的组合组件，但不能单独解决历史兼容和共享目录身份。

### 方案 B：按完整业务目标持久化

- 规则：新键包含规范化游戏目录 + 实例 ID + 隔离模式（或等效业务目标），继续以实例为范围。
- 优点：修复同实例 NONE/FULL 互相污染（T1/T2）和不同目录/实例（T4）；与现有
  `ContentInstallTarget` 语义一致；不需要改变 `instanceKey` 的账号用途，只需独立 Mod 键。
- 风险：不能修复两个 NONE 实例共享同一 `game/mods` 的 T3；不能解决 T7/T8 的文件-配置优先级；
  历史记录仍没有隔离模式，迁移归属不可靠；不提供 R7 所需的物理资源键。
- 结论：能修复一部分业务隔离，但不能作为最终唯一身份。

### 方案 C：按实际 Mod 目录持久化

- 规则：新键基于实际生效的 `modsDirectory`（经 `InstanceLayout`/`GameDataLayout`，整合包强制
  FULL）规范化路径 + 基础文件名；建议使用独立新配置键，保留旧 `disabledMods` 以便兼容/降级。
- 优点：同时覆盖 NONE 跨实例共享、FULL 实例独立、同实例 NONE/FULL 独立、整合包强制 FULL；
  与 R7 的物理资源身份 `(modsDirectory, baseFileName)` 对齐；可作为后续调度的资源键基础。
- 风险：历史旧记录没有目录字段，迁移无法可靠推断；符号链接/路径别名/Windows 大小写需要额外
  规范化策略；T10 双文件仍需要冲突策略；需要新增设置键、读取/写入/迁移测试；不修改
  `instanceKey` 以保护账号绑定。

### 9.1 八维度对比

| 维度 | A 后缀权威 | B 业务目标 | C 实际 Mod 目录 |
|---|---|---|---|
| 数据正确性 | 部分：T1/T2/T3 可改善，但 T7 与 T10 有歧义 | 部分：修复 T1/T2/T4，不修复 T3 | 较好：覆盖 T1/T2/T3/T4/T11，T10 需额外冲突策略 |
| 旧配置兼容性 | 中：容易误改 T7 兼容行为 | 中：旧记录无 mode，迁移不明 | 中偏难：旧记录无目录，需保守迁移；可用独立键保留旧数据 |
| 实现复杂度 | 低到中 | 中 | 高：路径解析、独立键、迁移、冲突处理 |
| 文件与设置一致性 | 磁盘优先但配置仍可能残留 | 同一业务目标内较一致，共享 NONE 仍错 | 最接近物理文件一致；需定义配置/后缀优先级 |
| 回滚能力 | 现有文件回滚可保留 | 现有文件回滚 + 设置原子写 | 现有文件回滚 + 新键原子写；迁移需额外快照 |
| 对 R7 的影响 | 仍缺少物理资源键 | 仍需 R7 资源键 | 可直接复用 `(modsDirectory, baseName)`，最契合 R7 |
| 对后续调度器的影响 | 仍可能按实例误并行 | 仍可能按实例误并行 | 可按实际资源目录/文件互斥，适合调度器 |
| 用户数据丢失风险 | 中：可能误启用历史配置禁用 | 中：迁移归属错误影响业务状态 | 中偏高：迁移必须保守；T10 若不处理会删除双文件，风险最高 |

### 9.2 推荐组合

推荐 **C 作为主身份 + A 的磁盘存在性规则作为冲突/物理判断 + 保留旧键的保守兼容层**：

- 新状态键按实际规范化 `modsDirectory` + 基础文件名保存；业务目标 `ContentInstallTarget` 继续
  负责安装/查询范围，不用业务目标替代物理资源身份。
- 扫描时以实际 `modsDirectory` 对应的新状态读取；`.disabled` 与 `.jar` 同时存在时标记冲突，
  不静默覆盖、删除或重命名；配置禁用与启用磁盘文件的历史兼容按第 8 节约束保留，不静默启用 T7。
- 独立新键避免改写 `instanceKey` 的账号绑定语义；旧 `disabledMods` 不删除、不复制到两个目录。
- 迁移前仅记录可观察候选，模糊记录保持 legacy 状态并要求显式处理，不以当前隔离设置充当证据。

该组合尚未实现；R6b 应先定义冲突状态、迁移策略和回滚测试，再改代码。

## 10. 推荐方案与迁移步骤

推荐方案：方案 C 的实际 `modsDirectory + 基础文件名` 新状态，配合方案 A 的磁盘后缀/冲突判断和
旧配置保守兼容；不改变 `instanceKey` 和 `instanceAccounts`。

建议迁移步骤如下（均为 R6b 建议，不是本轮实现）：

1. **冻结旧数据**：先只读旧 `disabledMods`；在正式写入前对 `settings.properties` 做原子备份，
   保留原始属性内容。
2. **引入独立新键与版本标记**：新增新状态属性与迁移版本标记；旧 `disabledMods` 保持原样；不改变
   `SettingsCodec.instanceKey` 和 `AccountSettingsRepository` 的 41/50/109/113 行。
3. **建立实际目录解析**：后端通过 `InstanceLayout`/`GameDataLayout` 的 effective isolation
   解析 `modsDirectory`，将 `FULL`/`NONE`/整合包强制 `FULL` 统一为规范化绝对路径；不在 FX 线程
   做文件探测。
4. **分类旧记录**：
   - 仅有一个候选实际目录存在匹配文件：记录为候选迁移项，但标记“由当前磁盘推测”，不把当前
     隔离设置当历史证据；可要求显式确认或在迁移报告中列出。
   - 两个候选目录都有同名文件、两个都没有文件、无法解码或包含 null 值：保留旧记录并标记未解决；
     不复制、不删除、不自动重命名。
   - 旧键指向已被移动/删除的目录：保留原记录；不做路径猜测。
5. **先读后写**：新键存在时优先使用新键；没有新键时按保守兼容策略读取旧键，避免旧用户突然
   变启用。T7 配置单独禁用保持禁用；T10 双文件保持冲突而非自动清理。
6. **写入路径**：新的启停/更新操作只写新键；文件改名与设置写入保持现有顺序和回滚；设置写入
   失败时恢复文件，旧键不被破坏。
7. **幂等迁移**：使用版本标记与确定性目标键；迁移完成后重复启动跳过；部分失败保留旧键和快照，
   修复后可重试，不重复追加文件名。
8. **兼容与降级**：保留旧 `disabledMods` 至少一个迁移周期；旧启动器会忽略新键并继续读旧键，
   该降级限制写入发布说明；不得声称旧启动器自动获得新隔离语义。
9. **冲突与用户提示**：T10 的双文件冲突应阻止自动更新/启停或要求用户选择，不能在后台执行
   `deleteOtherCandidates` 双删。
10. **验证矩阵**：在临时目录回归 T1–T12、设置写入失败回滚、账号键不变、迁移幂等、旧 launcher
    降低兼容场景和 Windows/符号链接风险；不访问真实用户设置。

## 11. R6b 建议修改文件和方法

| 文件 | 方法/字段 | 建议 |
|---|---|---|
| `CAMLBackend/.../api/BackendInstances.java` | `modsDirectory`（`:544-547`）、`inspectInstance`（`:191-201`）、`setModDisabledLocked`（`:271-320`）、`updateInstanceModLocked`（`:477-542`）、`checkInstanceModUpdates`（`:384-430`）、`loadInstanceModIcon`（`:373-377`） | 统一解析实际 `modsDirectory`；启停/更新/扫描/图标读取使用同一实际目录身份；保留旧入口签名和 `ContentInstallTarget` 的显式隔离参数 |
| `CAMLBackend/.../settings/ModStateSettingsRepository.java` | `disabledMods`（`:21-25`）、`setModDisabled`（`:29-34`）、`replaceModState`（`:36-44`） | 增加按 `Path modsDirectory`（或实际目录键）读写的新方法；旧方法保留为兼容读取/迁移入口 |
| `CAMLBackend/.../settings/SettingsCodec.java` | `updateModState`（`:42-67`）、`parseDisabledMods`（`:109-119`）、`instanceKey`（`:121-127`） | 新增新键编解码与迁移版本标记；不得修改 `instanceKey`；修复 null 值条目和非法 JSON 的兼容/保留策略 |
| `CAMLBackend/.../settings/SettingsSchema.java` | `DISABLED_MODS_KEY`（`:58` 附近） | 新增独立新状态键与迁移标记常量，保留旧 `DISABLED_MODS_KEY` |
| `CAMLBackend/.../settings/SettingsService.java` | `disabledMods`（`:237-239`）、`setModDisabled`（`:241-244`）、`replaceModState`（`:246-251`） | 增加实际 Mod 目录维度门面重载；旧方法保留兼容语义 |
| `CAMLBackend/.../instance/content/InstanceInspector.java` | `inspect`（`:27-53`）、`scanMods`（`:97-123`） | 接收/解析按实际目录作用域的禁用集合；明确双文件冲突时的扫描行为，避免 UI 同名覆盖 |
| `CAMLBackend/.../instance/layout/InstanceLayout.java`、`GameDataLayout.java` | `gameDataDirectory`/`effectiveIsolation`/`resolveForInstance` | 复用现有 effective isolation；不复制目录规则到设置层，可由后端新增只读 `modsDirectory` 解析辅助方法 |
| `CAMLBackend/.../settings/AccountSettingsRepository.java` | `instanceAccountId`（`:37-43`）、`setInstanceAccountId`（`:45-58`）、`moveInstanceAccountBindings`（`:90-122`） | 不修改账号键编码；仅增加回归测试确保账号迁移和 `instanceKey` 完全不变 |
| `CAMLFront/.../view/instance/ManageInstancesView.java` | `resolveInstallTarget`（`:257-289`）、`toggleMod`（`:702-731`） | R6b 的禁用状态新键由后端解析实际目录即可；保留当前目标冻结，R7 另行处理更新资源键 |
| 测试 | `CAMLBackend/src/test/.../InstanceModToggleTest.java`、`InstanceModUpdateTest.java`、`SettingsServiceTest.java`、`InstanceContentLockTest.java`；可新增独立测试类 | 增加 T1/T2/T3/T4/T7/T8/T9/T10/T12、迁移幂等、设置失败回滚、账号键不变、整合包强制 FULL 的回归；不把本次探针的预期失败混入正式测试 |

**不建议在 R6b 直接修改**：`ContentInstallTarget` 字段构成、`ModUpdateKey`（属于 R7 物理资源身份）、
`InstanceInstallLock` 的实例锁策略（需与 R7/调度器一起设计）和 `AccountSettingsRepository` 的
`instanceKey` 编码。

## 12. 风险及未验证事项

### 12.1 已确认风险

- **跨隔离模式污染**：同一实例 NONE/FULL 同名文件共享 `disabledMods` 记录，T1/T2 已复现。
- **共享 NONE 物理文件不一致**：A、B 使用同一 `game/mods` 但分别保存记录，T3 产生磁盘启用而 A
  仍禁用的状态。
- **双文件更新数据丢失**：T10 中同时存在 `old.jar` 与 `old.jar.disabled` 时，更新会删除两个旧
  文件（`BackendInstances.java:131-137,522-526`），需要 R6b 先定义冲突策略。
- **JSON null 条目运行时异常**：`disabledMods` 中实例值为 null 时，读取和写入出现 NPE
  （T12），不是可降级的配置损坏。
- **非法 JSON 后续写入会覆盖原值**：当前没有隔离/备份该语义损坏值，R6b 迁移必须先备份并保留
  未解析原始记录。
- **跨实例并发锁不足**：`InstanceInstallLock` 以实例 ID 为锁身份（`InstanceInstallLock.java:51-57`），
  两个 NONE 实例可并发操作同一物理文件；未在本次做并发压力实验。
- **路径别名风险**：`toAbsolutePath().normalize()` 不解析符号链接；Windows 文件名大小写和路径
  别名可能产生不同键；本轮 Linux 环境未验证。
- **R7 未修复**：`ModUpdateKey` 仍以 `ContentInstallTarget + currentFileName` 去重，两个 NONE
  实例共享物理文件时仍可重复提交更新；R6b 不应假装已解决。

### 12.2 未验证事项

- 未在 Windows 上验证大小写不敏感目录/文件名、盘符大小写、路径别名和符号链接下的新键行为。
- 未对真实用户 `settings.properties` 做迁移；本阶段禁止实施迁移。
- 未用旧版启动器真实二进制验证降级后的配置读写；仅基于旧代码读取旧键语义分析。
- 未做多进程/高并发下两个 NONE 实例同时启停或更新的压力测试；仅依据锁实现判断风险。
- 未验证任务调度器接入 R7 资源锁后的行为（尚未开始）和网络/崩溃中断下的迁移恢复。
- 本轮只执行了只读临时探针和正式回归测试；修复 R6、R7 及迁移实现留给后续任务。

## R6b 实际落地结果与剩余边界

本节记录 R6b 完成后的实际实现边界，不替代前文 R6a 的历史实验记录。新显式状态由规范化绝对
`modsDirectory` 与基础文件名组成，正式扫描、启停和更新均已接入；旧 `disabledMods` 仍作为兼容读取
路径保留，当前没有自动迁移旧记录的正式触发链路。

### T1–T12 当前状态对照

| 编号 | 原始问题 | 当前实现策略 | 现有测试证据 | 已解决部分 | 仍受历史兼容或平台限制的部分 |
|---|---|---|---|---|---|
| T1 | NONE 禁用污染 FULL | 显式状态按实际 `modsDirectory + baseFileName` 持久化，NONE 与 FULL 使用不同目录键；旧 `disabledMods` 记录仍按实例键兼容但无法推断原隔离模式 | `ModStateLifecycleIntegrationTest#t11`、`#t12`、`#t13`、`#t36`；`InstanceModStateReadTest#t41`、`#t42` | 新的显式状态不再跨 NONE/FULL 目录污染；整合包强制 FULL | 未处理的旧实例级记录没有目录字段，仍可能作用于同实例两个目录；不自动迁移 |
| T2 | FULL 禁用污染 NONE | 与 T1 相同，按实际目录分键读取显式状态；旧记录仅保留兼容优先级 | `ModStateLifecycleIntegrationTest#t11`、`#t12`、`#t36`；`InstanceModStateReadTest#t41`、`#t42` | 新的显式状态和正式扫描不再反向污染另一目录 | 旧实例键记录的原始隔离模式不可靠；保留兼容，不能宣称所有旧状态已迁移 |
| T3 | 两个 NONE 实例共享同一物理文件且配置永久不一致 | 两个 NONE 实例解析到同一规范化 `modsDirectory`，共享显式目录状态和物理文件；正式扫描读取共享结果 | `ModStateLifecycleIntegrationTest#t07`、`#t08`、`#t36`；`InstanceModStateReadTest#t43`、`#t44` | 共享目录的状态共享跨 Backend 重建保持一致 | `InstanceInstallLock` 按实例身份加锁，两个 NONE 实例没有统一物理互斥；`ModUpdateKey` 仅前端目标去重；并发归 R7 |
| T4 | 两个 FULL 实例需要独立状态 | 两个 FULL 实例使用各自规范化版本目录下的 `mods` 键；显式状态和物理目录均独立 | `ModStateLifecycleIntegrationTest#t09`、`#t10`、`#t36`；`InstanceModStateReadTest#t45` | 两个 FULL 实例的同名文件可独立启停和更新 | 符号链接、挂载点、大小写别名和外部替换仍未解析为物理身份；属于 R7 范围 |
| T5 | 禁用后同名更新 | 更新目标是否为禁用由配置层禁用和物理 `.disabled` 后缀共同决定；同路径使用 `AtomicFiles.replace`，名称不变时保留禁用状态 | `ModStateLifecycleIntegrationTest#t02`；`ModUpdateTransactionTest#t02NormalSameNameUpdate`、`t03DisabledSuffixSourceStaysDisabled` | 同名更新完整保留物理后缀和目录级状态；发布前做身份与摘要复核 | 文件系统与配置仍不是断电原子事务；不完整回滚会把 staging 作为恢复资料保留 |
| T6 | 禁用后异名更新 | 更新后通过 `replaceModStateForDirectory` 删除旧基础文件名键并写入新键；禁用目标使用 `.disabled` 后缀 | `ModStateLifecycleIntegrationTest#t01`、`#t04`、`#t05`、`#t33`；`ModUpdateTransactionTest#t01NormalDifferentNameUpdate`、`t11DifferentNamePersistFailureRestoresSourceAndRemovesTarget` | 异名更新正确迁移显式状态并清理旧键；失败可回滚旧源和已发布目标 | 未处理旧记录在旧显式键移除后仍可能重新参与兼容读取；不能描述为自动迁移 |
| T7 | 磁盘启用但历史配置禁用 | 保留旧 `disabledMods` 配置禁用语义；显式 `ENABLED` 可覆盖配置层旧禁用，但物理 `.disabled` 后缀仍然优先 | `ModStateLifecycleIntegrationTest#t15`、`#t17`；`InstanceModStateReadTest#t50UnprocessedLegacyDisabledRecordKeepsJarDisabled`；`ModStateTogglePersistenceTest#t82`、`#t85` | 旧配置单独禁用仍被尊重；显式 ENABLED 可明确覆盖旧配置记录 | 旧记录仍实例级且没有自动迁移；物理后缀不会因显式 ENABLED 自动消失 |
| T8 | 磁盘禁用但配置为空 | 扫描以物理 `.disabled` 后缀（忽略大小写）判定禁用；更新沿用实际后缀生成禁用目标 | `ModStateLifecycleIntegrationTest#t02`；`InstanceModStateReadTest#t48`；`ModStateTogglePersistenceTest#t86`；`ModUpdateTransactionTest#t03DisabledSuffixSourceStaysDisabled` | 磁盘启用/禁用后缀与更新结果一致，显式状态不覆盖物理后缀 | 平台大小写语义仍需按目标文件系统验证；当前只在本地 Linux 文件系统实测 |
| T9 | 大小写 `.DISABLED` 后缀兼容 | `ContentFileResolver.isDisabled` 忽略大小写；启用以规范 `.jar` 恢复，禁用写入规范小写 `.jar.disabled`；匹配候选另做无损文件名往返校验 | `ModStateLifecycleIntegrationTest#t06`；`InstanceModStateReadTest#t49`；`ModUpdateTransactionTest#t138RawByteUppercaseDisabledSuffixRejected` | 合法大小写后缀兼容，规范化写入符合正式命名 | 真实 Windows 大小写不敏感环境未做实机验证；原始非法字节同显示名仍按 R4 保护拒绝 |
| T10 | 同时存在启用与禁用文件 | 扫描仍返回两个同名 `InstanceMod` 条目且不写入；正式启停与更新要求唯一候选，遇到双文件冲突直接拒绝并保留两者 | `ModStateLifecycleIntegrationTest#t28DoubleFileConflictScanAndFixtureRepairThenUpdate`；`InstanceModStateReadTest#t51BothEnabledAndDisabledConflictFilesAreListedWithoutWrites`；`ModUpdateTransactionTest` 冲突用例 | 正式启停和更新不再删除或覆盖双文件，夹具移除冲突后可以恢复合法操作 | 扫描结果没有自动合并成唯一 Mod；UI 按文件名字典展示时仍存在同名覆盖风险 |
| T11 | 整合包应强制 FULL | `GameDataLayout.effectiveIsolation` 检测 `.caml-modpack.json` 后强制 FULL；`InstanceLayout`、扫描、启停和更新统一使用版本目录 | `ModStateLifecycleIntegrationTest#t13`、`#t36`；`InstanceModStateReadTest#t40ModpackForcesFullDirectoryEvenWhenNoneRequested` | 即使显式传入 NONE，整合包操作仍落在 `versions/<instance>/mods`，根目录不变 | 未解决物理路径别名；旧记录无法推断原隔离模式的历史边界仍保留 |
| T12 | 历史配置损坏、严格读取与迁移拒绝 | 旧普通读取 `SettingsService.disabledMods` 保留兼容语义（非法旧 JSON 读取为空，部分记录按可解码部分读取）；目录级严格读取 `configuredDisabledModsForDirectory` 与严格写入拒绝 PARTIAL/INVALID 旧记录、INVALID/UNSUPPORTED 快照或历史；迁移规划器对非法输入标记 BLOCKED | `InstanceModStateIntegrationTest#t63DuplicatePropertiesRejectedStrictly`、`#t64LegacyInvalidRejected`、`#t65LegacyPartialRejected`、`#t66SnapshotInvalidRejected`、`#t67SnapshotUnsupportedVersionRejected`、`#t68HistoryInvalidRejected`、`#t69HistoryUnsupportedVersionRejected`、`#t70GeneralSettingsStillQuarantineCorruptProperties`；`ModStateLifecycleIntegrationTest#t19`、`#t37`、`#t38`；`ModStatePersistenceTest`、`ModStateSnapshotCodecTest`、`ModStateMigrationPlannerTest` | 严格读取不再覆盖损坏配置；无效快照目录、相对目录和未处理损坏状态被明确拒绝；旧普通读取仍可兼容 | 旧普通读取入口、严格状态入口与迁移拒绝语义并不相同，不能混写；当前没有自动修复或自动迁移链路 |

### 实际配置结构

`settings.properties` 实际使用三个 Mod 相关属性。以下 JSON 均为 `Properties.load` 解码后的逻辑值；目录、
实例键和文件名为虚构示例。

- `disabledMods`：旧实例级兼容记录，结构是 `Map<instanceKey, List<baseFileName>>`，没有版本字段。示例
  `legacyInstanceKey` 是对虚构 `/srv/caml-example/game\ninstance-a` 的 Base64URL 编码：

```json
{
  "L3Nydi9jYW1sLWV4YW1wbGUvZ2FtZQppbnN0YW5jZS1h": ["old.jar"]
}
```

- `modStateSnapshot`：目录级显式状态，`CURRENT_VERSION = 1`。根字段严格为 `version`、`entries`；每个条目
  严格为 `modsDirectory`、`baseFileName`、`state`，其中 `state` 只能是 `ENABLED` 或 `DISABLED`。
  `modsDirectory` 必须是规范化绝对路径，`baseFileName` 不含 `.disabled` 后缀：

```json
{
  "version": 1,
  "entries": [
    {
      "modsDirectory": "/srv/caml-example/game/mods",
      "baseFileName": "demo.jar",
      "state": "DISABLED"
    }
  ]
}
```

- `modStateMigrationHistory`：已处理旧记录的持久化凭据，`CURRENT_VERSION = 1`。根字段严格为 `version`、
  `processed`；每个条目严格为 `legacyInstanceKey`、`legacyFileName`：

```json
{
  "version": 1,
  "processed": [
    {
      "legacyInstanceKey": "L3Nydi9jYW1sLWV4YW1wbGUvZ2FtZQppbnN0YW5jZS1h",
      "legacyFileName": "old.jar"
    }
  ]
}
```

当前严格持久化基础设施可以生成和校验上述结构，但生产代码没有调用
`ModStateMigrationCoordinator.migrate` 的自动迁移触发点；不得把 R6b 描述为已完成旧状态自动迁移。

## R7 共享 Mod 目录互斥后的状态边界

> 补充日期：2026-12-31；基线：`e4b8b5bb89ea41b9c64a2083db52082b484a9066`。
> R6a 历史审计与 R6b 落地结论保持不变，本节只记录 R7 完成后的共享目录写入语义。

- 两个 NONE 实例共享同一实际 `<game>/mods` 目录，因此共享 `modStateSnapshot` 中同一
  `ModStateKey(modsDirectory, baseFileName)` 的显式状态；但 `ContentInstallTarget` 与
  `ModUpdateKey` 仍按实例区分，是两个不同的前端业务目标。
- 同 JVM 内，Mod 启停、Mod 更新、普通 MOD 下载和 OptiFine NONE 共享发布均通过规范化绝对
  `modsDirectory` 的 `ModDirectoryLock` 协调提交；显式状态在目录锁内通过
  `SettingsService`/`SettingsStore.writeLock` 读写。更新下载期间释放目录锁，提交前重读有效禁用状态，
  发现变化时拒绝提交，避免用过期的 `wasDisabled` 覆盖另一实例已经完成的启停结果。
- 目录锁只覆盖同 JVM、规范化路径维度的共享写入；符号链接/挂载点/大小写别名、不同 JVM 或进程、外部文件
  系统替换仍不在完整物理互斥保证内。独立 `SettingsService` 实例仍不共享 `SettingsStore.writeLock`；
  扫描保持无共享读锁，可能观察到异名更新发布与配置提交之间的中间状态。这些边界继续保持，不因 R7 被
  描述为已解决。
