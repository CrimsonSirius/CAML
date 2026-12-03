# 变更记录

本文件按轮次记录“审计 → 修复”的落地情况。每条改动对应一个独立提交，说明现象、原因、
修复方式、影响面和为它补上的回归测试。**没有实施的内容统一记在每轮末尾的“未实施项”**，
并同步到 [architecture.md](architecture.md) 第 10 节“测试与当前限制”。

约定：

- 提交粒度 = 问题粒度，一个缺陷/一项架构改动一个提交，便于二分定位和单独回滚。
- 每个正确性修复都必须带一个能复现原问题的用例；跨模块行为变化要顺带更新文档。
- 语言文案通过 `:CAMLLanguage:generateTranslation` 生成，不手改 `lang/*.json`。

---

## 2026-12-03 文档全量同步

基线：`8be1a4c`。本轮只更新文档，不改变代码行为；历史审计小节保留原样，用于追溯当时的
问题与修复，不作为当前实现状态。

- 现状类 `design` 文档（architecture/auth/runtime/ui/version-download-and-launch/Implement/package）
  的核对日期更新为 2026-12-03，基线更新为 `8be1a4c`。
- `architecture.md`：同步组合根/域工厂、ArchUnit 边界、Java 建议与禁用、账号损坏隔离、
  natives 增量解压、安装器重试上限、内容事务和当前限制。
- `version-download-and-launch.md`：补充安装前 Java 建议、最接近运行时选择、manifest
  classpath 回退、natives 增量清理、停止能力边界和 staging 残留风险。
- `auth.md`：补充 `accounts.json`/`secret.key` 损坏隔离、authlib-injector TOFU 语义和恢复测试。
- `runtime.md`：补充 60 秒扫描缓存、禁用路径、JavaVersionAdvisor 软建议和前端阻塞确认。
- `ui.md`：补充 Java 安装/启动建议窗口、Java 禁用/重新启用状态和实例页现状。
- `Implement.md`：移除“实例页空白占位”等过时表述，更新测试规模与未实现清单。
- `package.md`：补充当前测试规模和手动 `real-client-smoke` 工作流。
- `TODO.md`：按当前代码重排已完成基线、P0/P1 待办、实施顺序和测试矩阵。

验证：

```bash
./gradlew test --console=plain
```

结果为 `BUILD SUCCESSFUL`；测试产物统计 133 个测试类、561 个测试方法，0 failure / 0 error /
0 skipped。最近一次 JaCoCo 行覆盖约为 Backend 74.9%、Front 13.8%、Language 99.4%。

---

## 2026-12 crimson：全项目审计后的修复

### 0. 范围与验证

审计对象：`README.md`、`design/` 下全部文档、四个模块的构建脚本（含
`gradle/libs.versions.toml`）以及抽样源码。检查项为：文档与实现是否一致、模块边界是否
被破坏、生命周期与线程模型是否符合约定、错误处理与持久化是否会造成数据损坏。

验证方式（单次、非并行运行，避免多个 Gradle 同时跑同一 `build/` 目录）：

```powershell
.\gradlew.bat test --console=plain --no-daemon
```

| 模块 | 测试类 | 测试方法 | failure | error | skipped |
|---|---|---|---|---|---|
| CAMLBackend | 100 | 441 | 0 | 0 | 0 |
| CAMLFront | 30 | 108 | 0 | 0 | 0 |
| CAMLLanguage | 1 | 4 | 0 | 0 | 0 |
| CAMLUI | — | 无用例 | — | — | — |
| **合计** | **131** | **553** | **0** | **0** | **0** |

依赖安全检查：5 个直接依赖（Gson、Log4j、TwelveMonkeys WebP、JavaFX、JUnit）无已知 CVE。

### 1. 提交总览

| 提交 | 类型 | 一句话 |
|---|---|---|
| `5f4a67e` | 重构 | 组合根拆成“共享记录 + 域工厂” |
| `2f78363` | 修复 | 账号文件与密钥损坏时隔离而不是丢弃 |
| `5add959` | 修复 | 安装器依赖库重试加上限 |
| `b8e0537` | 修复 | version JSON 的 SHA-1 改为对原始字节校验 |
| `8e44bc7` | 修复 | 启动回退路径剥离所有 classpath 参数形式 |
| `1f7b4b5` | 修复 | 线程池关闭后的提交视为已取消 |
| `b360c63` | 重构 | 删除组合根里三个从未使用的 builder |
| `ae1f92a` | 构建 | `CAMLLanguage` 改为 `api` 依赖 |
| `a72728f` | 测试 | 用 ArchUnit 固化模块硬边界 |
| `24668e5` | 修复 | 移除 CAMLUI 最后一处硬编码颜色 |
| `d5770e3` | 修复 | 合并搜索的页大小与翻页偏移保持一致 |
| `6b95297` | 修复 | 默认游戏目录的自定义展示名可以读回 |
| `0b9f07e` | 修复 | 默认目录的本地化名字不再落盘 |
| `ada982f` | 性能 | natives 改为增量解压 + 清理陈旧文件 |
| `e3f981c` | 性能 | Java 探测结果加 60s 缓存与显式失效 |
| `7900635` | 修复 | Java 探测不再与 reader 线程竞态读缓冲 |
| `74cd54b` | 文档 | README 结构树与“尚未实现”清单纠偏 |
| `2d51ae1` | 文档 | architecture 记录本轮落地内容 |

### 2. 正确性修复

#### 2.1 安装器依赖库下载无上限重试

- **位置**：`CAMLBackend` `loader/InstallerLibraryDownloader.java`
- **现象**：Forge / NeoForge 安装器的依赖库下载包裹在 `while (true)` 里。下载源长期不可用
  （镜像挂掉、网络中断）时任务永远不结束，安装页一直转圈，用户只能杀进程，而且没有任何
  错误提示。
- **修复**：新增 `DEFAULT_MAX_RETRY_ROUNDS = 10`，重试循环改为有界 `for`；构造函数增加
  带上限的重载（保留原 5 参签名，`ExternalLoaderInstaller` 无需改动）；轮次用尽后抛出
  `BackendException(BackendError.of("loader.libraries.downloadFailed", loaderName, rounds), lastFailure)`，
  把最后一次 IO 失败作为 cause 保留。
- **配套**：新增错误码文案 `loader.libraries.downloadFailed`（中英），其余 9 个语言回退到
  英文，通过生成器重建 `lang/*.json`。
- **测试**：新增 `InstallerLibraryDownloaderTest`
  （恒返回 500 的本地 `HttpServer` 验证 3 轮上限并断言错误码参数、拒绝负数上限、跳过没有
  可下载库的安装器）。

#### 2.2 账号索引损坏会被下一次写入覆盖

- **位置**：`CAMLBackend` `auth/store/AccountStore.java`
- **现象**：`read()` 在解析失败时返回空列表。下一次 `upsert()` 会把“只有这一个账号”的
  结果 `write()` 回去，用户其余账号被静默删除且无从恢复。
- **修复**：解析失败先把 `accounts.json` 改名成 `accounts.json.corrupt-<epochMillis>`
  （优先 `ATOMIC_MOVE`，不支持时降级为普通移动）再按空列表返回；如果改名本身失败就向上抛，
  保证“要么文件还在，要么有备份”。类注释同步说明这一约定。
- **测试**：新增 `AccountStoreRecoveryTest.quarantinesCorruptAccountFileInsteadOfOverwritingIt`
  （截断的 JSON → 空列表、原文件已消失、备份内容与原文逐字节一致）。

#### 2.3 密钥文件损坏导致所有保存永久失败

- **位置**：`CAMLBackend` `auth/store/SecretCipher.java`
- **现象**：`secret.key` 长度不对时直接 `throw new IOException("账号密钥长度无效")`。
  读取路径仍能工作（旧 token 已在内存），但新增账号、切换账号、刷新 token 全部失败，
  用户被卡在“能看不能改”的状态。
- **修复**：抽出 `readExistingKey()`：文件缺失 / 不可读 / 长度不符一律返回 `null` 并触发
  重新生成；旧文件先改名为 `secret.key.corrupt-<epochMillis>`。
- **测试**：`AccountStoreRecoveryTest.regeneratesSecretKeyWhenItIsDamaged`
  （3 字节坏 key → 生成 32 字节新 key，备份保留原长度，token 可正常往返）。

#### 2.4 version JSON 的 SHA-1 校验基于解码后的字符串

- **位置**：`CAMLBackend` `metadata/VersionManifestService.java`
- **现象**：先用 `BodyHandlers.ofString` 拿到字符串，再 `text.getBytes(UTF_8)` 算 SHA-1。
  响应里只要有非法 UTF-8 字节，解码就会替换成 U+FFFD，哈希必然不匹配并抛
  `metadata.versionJsonHashMismatch`；由于所有下载源共用这段逻辑，一次坏字节会让**全部**
  源都被判为不可信，用户完全无法下载版本。
- **修复**：新增 `fetchBytes` / `fetchParsedFromSourcesBytes`（配合私有函数式接口
  `ByteParser<T>`），把 `fetchFollowingRedirects` 泛化为接受任意 `BodyHandler`。
  `fetchVersionJson` 现在先对原始字节校验 SHA-1，再解码、解析。
- **测试**：`VersionManifestServiceTest.verifiesVersionJsonHashOverRawBytes`
  （把响应里一个字节改成 `0xFF`，断言仍然通过校验；测试用的 `handleBytes` 也顺带重构出来）。

#### 2.5 Java 探测输出与 reader 线程竞态

- **位置**：`CAMLBackend` `runtime/JavaLocator.java`
- **现象**：`reader.join(timeout)` 超时后仍继续读取 `ByteArrayOutputStream`，而 reader
  线程此时可能还在往里写。读到的可能是被截断的输出，进而误判 Java 版本。
- **修复**：`join` 之后检查 `reader.isAlive()`，仍存活就直接返回 `Optional.empty()`，
  宁可“这次没探到”也不返回错误版本。

#### 2.6 启动回退路径漏掉内联形式的 classpath 参数

- **位置**：`CAMLBackend` `launch/process/ProcessLauncher.java`
- **现象**：manifest 回退分支只剥离 `-cp <path>` 和 `--class-path <path>` 两个“单词 + 值”
  形式，`-cp=<path>`、`--class-path=<path>` 会原样传给游戏 JVM，可能拼出错误的
  classpath 导致找不到主类或加载错误版本。
- **修复**：抽出 `withoutClasspathOptions(...)` 与 `isClasspathOption` /
  `isInlineClasspathOption`，覆盖 `-cp`、`-classpath`、`--class-path` /
  `--classpath` 的两种书写形式。
- **测试**：`ProcessLauncherTest.stripsSeparateAndInlineClasspathOptions`、
  `keepsArgumentsThatOnlyLookLikeClasspathOptions`（`-cpfoo` 这类只是“看起来像”的参数必须保留）。

#### 2.7 线程池关闭后仍有提交

- **位置**：`CAMLFront` `controller/ControllerContext.java`
- **现象**：应用退出��� `shutdownNow()`，但已排队的 `Platform.runLater` 回调仍会调用
  `submit(...)`，`RejectedExecutionException` 直接抛到 JavaFX 事件线程，退出时刷一堆异常栈。
- **修复**：`submit` 捕获 `RejectedExecutionException`，返回 `cancelledTask()`，
  让调用方走正常的“已取消”分支（进度条收尾、按钮复位），而不是崩在事件线程上。

#### 2.8 合并搜索的页大小与翻页偏移不一致

- **位置**：`CAMLBackend` `mod/service/ModService.java`
- **现象**：同时查询 Modrinth 与 CurseForge 时，把两个源各 `pageSize` 条（共 2×）直接
  返回，但 `ModSearchPage.pageSize()` 仍是请求值。前端按 `pageIndex * pageSize` 计算
  offset，会重复显示上一页末尾的内容或跳过条目。
- **修复**：每源取 `pageSize * 2`（`MAX_PER_SOURCE_REQUEST = 100` 封顶）→ 合并按下载量
  降序 → 裁剪回 `pageSize` → 返回**请求的** `pageSize`；`hasNext` 汇总“任一源还能翻页”
  与“本轮被裁掉过条目”两种情况。
- **测试**：`ModServiceTest.mergedSearchKeepsPageSizeAndPagingOffsets`
  （两个源各 10 条、请求 `pageSize=8`，断言返回 8 条且 `pageSize()==8`、`hasNext()`）。

#### 2.9 默认游戏目录的展示名读不回来

- **位置**：`CAMLBackend` `settings/SettingsService.java`
- **现象**：`gameLocations()` 总是用“语言提供的默认名”覆盖默认目录一项，于是
  `setGameLocationDisplayName(默认目录, …)` 写进去的自定义名称永远读不出来。
- **第一版修复（`6b95297`）**：优先使用已保存的展示名。但这带来新问题——`gameLocations()`
  自己也会把当时的语言名写回磁盘，下次启动就被当作“用户自定义”，切换语言后名字不再变化。
- **最终修复（`0b9f07e`）**：判定标准改为“保存的名字是否与文件夹名不同”。
  只有真的改过名才算自定义；写回磁盘时默认目录一律落盘为文件夹名，界面仍然拿到当前语言
  的默认名。**这一条是第一次全量跑测试时被 `defaultLocationUsesProvidedLocalizedName`
  抓出来的回归**，因此单独成一个提交，并补了
  `customDefaultLocationNameSurvivesLanguageSwitch`（自定义名在切换语言后仍然生效）。
- **教训**：涉及“本地化文本落盘”的改动，必须同时验证“切换语言”和“用户自定义”两个方向。

### 3. 性能

#### 3.1 Java 探测缓存

- **位置**：`CAMLBackend` `runtime/JavaLocator.java`、`api/BackendJava.java`
- **现象**：一次启动链路里 `discover()` 会被多次调用，每次都重新扫描 Program Files、
  常见安装路径和 PATH，冷机上是数秒级开销。
- **修复**：实例级缓存 `DEFAULT_CACHE_TTL_MILLIS = 60_000`，内部用
  `record CachedDiscovery(List<JavaRuntime> runtimes, long scannedAtNanos)` 加双检锁；
  新增 `invalidate()` 供“设置页重新扫描”“添加手动路径”“下载安装 Java”三处显式失效。
  缓存 TTL 可通过包内构造函数注入，便于测试 0 TTL 与负数校验。
- **测试**：`JavaLocatorTest` 新增 `cachesScanResultsAndInvalidateForcesRescan`、
  `zeroTtlDisablesCaching`、`rejectsNegativeCacheTtl`。

#### 3.2 natives 增量解压

- **位置**：`CAMLBackend` `launch/prepare/NativeExtractor.java`
- **现象**：每次启动都先清空 `natives/` 再全量解压，重复擦写；被杀毒软件或残留句柄占用时
  删除会失败，直接导致启动失败。
- **修复**：只 `createDirectories`，解压过程中收集 `expected` 路径集合，结束后
  `pruneStaleFiles` 删除不在集合里的文件，再按深度优先移除空目录。既有 2 个用例保持通过。

### 4. 架构与构建

| 改动 | 说明 |
|---|---|
| 组合根拆域工厂（`5f4a67e`） | `CAMLBackend` 构造器改为 `Core` / `DownloadCore` / `LoaderStack` / `LaunchStack` / `AccountStack` 记录 + 静态工厂，域工厂只接收上游记录，从编译期约束“共享单例只能来自上游”，避免重复实例化（例如双份 `FileDownloader` 会带来双份线程池） |
| 删除死代码（`b360c63`） | `createLaunchStack` 里的 `JvmArgumentsBuilder`、`GameArgumentsBuilder`、`LaunchCommandBuilder` 三个局部变量从未被使用（`ProcessLauncher` 内部自建），删除后组合根不再保留误导性装配 |
| `java-library` + `api`（`ae1f92a`） | `BackendSettings` 的公开签名直接暴露 `LanguageSelectionMode`、`LanguageFallbackMode`、`LanguageService`；用 `implementation` 会让 `CAMLFront` 编译期看不到这些类型 |
| ArchUnit 边界测试（`a72728f`） | 新增 `com.tngtech.archunit:archunit-junit5:1.4.1`；`CAMLFront` 的 `ArchitectureBoundaryTest` 用 5 条规则断言第 1 节硬边界（后端不引 JavaFX、不反向依赖 front/ui、CAMLUI 只依赖 JavaFX、CAMLLanguage 无模块依赖、CAMLFront 不直接用 `ProcessBuilder`）。放在 `CAMLFront` 是因为它是唯一能同时看到四个模块字节码的位置 |
| CAMLUI 去硬编码颜色（`24668e5`） | `CamlSelectableText` 的 selection clip 原本填 `Color.BLACK`，改为 `Color.TRANSPARENT`，主题化不再被单点颜色破坏 |

### 5. 文档同步

- `design/architecture.md`：§4.1 补充“三个 builder 已删除”；新增 §4.2“依赖可见性与可执行
  约束”（`java-library` + `api` + ArchUnit）；§6.3 安装器重试改为“最多 10 轮，仍失败抛
  `loader.libraries.downloadFailed`”；§6.6 分页改为“每源 `pageSize*2`、合并后裁剪回
  `pageSize`”；§10 更新测试规模（131 类 / 553 方法）与未实现清单。
- `README.md`：结构树补齐本分支新增的 controller / view / 状态类；修正“尚未实现”里已经
  完成的项（启动错误对话框已接入、`ManageInstancesView` 不再是空二级页）；技术栈表加入
  ArchUnit；架构约束一节补上 ArchUnit 与 `CAMLFront` 的三处文件访问例外
  （classpath 资源、`CamlTheme` 主题 CSS、`FileChooser` / `DirectoryChooser`）。

### 6. 未实施项

以下问题在审计中被记录，但没有在本轮实施；它们**同时**写在
[architecture.md](architecture.md) 第 10 节和 `README.md` 的“尚未实现”清单里，避免文档
再次与实现脱节：

- Mod 依赖的递归安装；详情页目前只展示依赖信息。
- 游戏运行中的停止按钮；后端 `GameProcess.stop()` 已具备，前端未接入。
- 启动器隐藏 / 保留 / 关闭策略（关闭窗口时的行为选择）。
- 崩溃分析与实例修复向导。
- 整合包的更新 / 修复 / 导出（安装已支持 Modrinth `.mrpack` 与 CurseForge）。
- 内容寻址缓存：同一文件被多个版本引用时仍会重复下载。
- macOS 正式包与代码签名；启动器自更新。
- `CurseForgeClient` 的两处隐患：用 `downloadUrl.replace(fileName, …)` 做全局替换（文件名
  出现在目录名里时会替换错），以及 `pageSize=10000` 的全量历史抓取。
- `CAMLFront` 退出时对“进行中安装”的中断顺序（目前只保证不再抛 `RejectedExecutionException`）。
- `settings.properties` 的 schema 版本化与迁移框架。
- 错误码枚举化：`BackendError.code()` 目前仍是字符串常量。

### 7. 复现验证

```powershell
# 单模块
.\gradlew.bat :CAMLBackend:test --tests "org.chs.camlauncher.backend.auth.store.*" --no-daemon

# 全量（不要并行跑多个 Gradle，否则会争用 build/test-results 导致 EOFException）
.\gradlew.bat test --console=plain --no-daemon
```

用例统计以 `*/build/test-results/test/TEST-*.xml` 的 `tests` / `failures` / `errors` /
`skipped` 累加为准，不依赖控制台输出。

