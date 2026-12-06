# 变更记录

本文件按轮次记录“审计 → 修复”的落地情况。每条改动对应一个独立提交，说明现象、原因、
修复方式、影响面和为它补上的回归测试。**没有实施的内容统一维护在
[roadmap.md](roadmap.md)**，历史轮次中的“未实施项”仅保留当时的记录。

约定：

- 提交粒度 = 问题粒度，一个缺陷/一项架构改动一个提交，便于二分定位和单独回滚。
- 每个正确性修复都必须带一个能复现原问题的用例；跨模块行为变化要顺带更新文档。
- 语言文案通过 `:CAMLLanguage:generateTranslation` 生成，不手改 `lang/*.json`。

---

## 2026-12-06 版本比较同源、诊断覆盖跳过检查与发布侧加固

基线：`1af5292`。收尾 L1 并修掉三处会让版本号失真的问题：

- **版本比较同源**：新增 `CAMLVersion` 的 `Version`（`parse` / `compareTo`），按点分段、
  逐段用 `BigInteger` 比较、长度不足补 0；`equals`/`hashCode` 与比较结果一致（`1.2` 与 `1.02`
  相等但保留原始文本）。`VersionInfo.normalize` 与 `UpdateService` 改为共用它，
  删掉 `UpdateService` 里重复的正则与 `compareNumeric`。
- **R5 落地**：版本来自 `-Dcaml.version` 时 `UpdateService.checkForUpdate()` 返回新增的
  `UpdateCheckResult.Status.SKIPPED`，不发起请求、不写缓存。此前用 `-Dcaml.version=9.9.9`
  诊断会让界面稳定显示“已是最新”，把真实更新静默吞掉。
  前端把 `SKIPPED` 与 `UP_TO_DATE` 同样静默处理，不弹提示也不报失败。
- **非 tag 构建版本号**：新增 `.github/next-version.txt`（当前 `1.0.2`）与 `build.yml` 的
  `identity` job；两个 Package workflow 的非 tag 路径改用调用方版本号，缺失时直接失败。
  此前 `1.0.1` 已发布，而 `main` 上任何新代码出的包仍自称 `1.0.0`，装上去会被提示“有新版”。
- **tag 指向校验**：`Validate release` 改为比较 `git rev-parse HEAD` 而不是 `GITHUB_SHA`。
  注解标签（`v1.0.1` 就是）在 push 事件里 `GITHUB_SHA` 可能指向 tag 对象而非提交，
  原写法只对轻量标签放行。同时把 tag 类型与两个 SHA 写进 Run Summary。
- **产物名版本校验**：`Validate release` 断言每个包文件名都含本次 tag 版本号，
  挡住“tag 是 `1.0.2`、产物还是 `1.0.1`”的错配。

文档同步：`version.md`（新增 §2.5 之外的结构树条目、修正 asset 命名与 deb 下划线、
澄清 `dev` 与诊断覆盖的区别、`SKIPPED` 语义、§3.1 第 5 条）、`package.md`（非 tag 版本来源、
identity job、发布校验步骤）、`architecture.md` 第 11 节、`roadmap.md` 第 6/8 节、
`README.md`、`change-log.md`。

验证：

```powershell
.\gradlew.bat :CAMLVersion:test :CAMLBackend:test
.\gradlew.bat test
```

- 全量测试：141 个测试类、628 个测试方法，0 failure / 0 error / 0 skipped。
- `VersionTest` 7 例覆盖去前导 `v`、拒绝 `dev`/后缀/空段、逐段数值比较、缺失段补 0、
  超长数字段与 `equals`/`hashCode` 一致性。
- `UpdateServiceTest` 新增诊断覆盖用例：`SKIPPED` 且请求数为 0、不写缓存；
  并补“最新版本不可比较时抛 `IllegalArgumentException`”。

未实施：`build.yml` 的 `identity` job 与新的 `Validate release` 尚未在 GitHub 上实跑，
需要一次 tag 运行确认（含注解标签路径）；更新包下载校验、发布说明提炼与顶栏徽标仍未开始。

---

## 2026-12-05 Linux GPG detached 签名

基线：`ecb44d1`。Release job 发布 Linux 产物前强制签名最终校验和：

- 导入 `CAML_GPG_PRIVATE_KEY`，可选使用 `CAML_GPG_PASSPHRASE` 和 `CAML_GPG_KEY_ID`。
- 对 `SHA256SUMS-linux.txt` 生成 ASCII-armored detached signature。
- 发布 `SHA256SUMS-linux.txt.asc`、`caml-release-key.asc` 和 `caml-release-key.fingerprint`。
- 上传后回读公钥与签名并执行 `gpg --verify`，再校验本地/远端 SHA256SUMS 一致。
- 缺少私钥时发布失败，避免上传未签名的 Linux 产物。
- 文档补充验证命令和密钥配置；RPM 内嵌签名、APT/DNF 仓库签名和 Windows 签名仍未实现。

验证：actionlint、workflow YAML 解析、临时 GPG Ed25519 密钥 detached 签名与验签。

---

## 2026-12-05 更新检查模式与提示卡片

基线：`ecb44d1`。完善“启动器 → 更新”页：

- 新增持久化 `UpdateCheckMode`（AUTO / MANUAL）；AUTO 默认，启动后检查一次，MANUAL 只在点击按钮时检查。
- 启动检查由 `CAMLApplication.start()` 在窗口显示后触发，每次应用启动只调用一次。
- 检查失败继续在“跳转到官网”右侧显示“检查更新失败”。
- 取消成功结果的右侧文案；发现新版本时显示类似 xrandr 的全局遮罩卡片，显示
  “检查到新版本”和最新版本号，底部提供“关闭 / 更新”。
- “更新”按钮暂不接下载逻辑，保留后续 L2 下载入口。
- 新增设置持久化测试、AUTO/MANUAL 启动检查测试和新版本遮罩测试。

验证：`./gradlew test`。

---

## 2026-12-05 手动更新检查

基线：`ecb44d1`。在“启动器 → 更新”页接通手动检查：

- 新增 `backend/update` 领域与 `BackendUpdate` facade；查询 GitHub
  `repos/CrimsonSirius/CAML/releases/latest`，使用 `VersionInfo.userAgent()`。
- 解析 `tag_name` 并做数字点版本比较；`dev`/不可比较的当前版本在存在 release 时视为有新版本。
- 成功结果写入 `~/.caml/cache/update.json`，24 小时内重复点击不发起请求；失败结果不缓存。
- GitHub 404（当前无 release）、403/5xx、超时、坏 JSON 都进入失败状态，不崩溃、不显示“已是最新”。
- 设置页“检查更新”按钮异步执行检查，在跳转按钮右侧显示“正在检查... /
  有新版本 / 已是最新 / 检查更新失败”；检查期间禁用按钮。
- 新增 `UpdateServiceTest` 覆盖成功、缓存命中/过期、404、坏 JSON 和版本比较；
  扩展 `LauncherUpdateSettingsViewTest` 覆盖三种结果状态。

验证：`./gradlew test`。

---

## 2026-12-05 启动器更新设置占位

基线：`ecb44d1`。在设置页新增“启动器”子页，位于“外观”之后、“关于”之前：

- 新增 `LauncherUpdateSettingsView`，包含“更新”分组和“检查更新 / 跳转到官网”两个按钮。
- “检查更新”暂不绑定动作；“跳转到官网”通过后端 URL 打开器跳转到项目 GitHub 页面。
- 导航新增 `SettingsView.Section.LAUNCHER`，侧栏顺序为游戏、Java、下载、账号、外观、启动器、关于。
- 新增语言键 `settings.section.launcher` 与 `settings.launcher.update.*`；简体/繁体提供本地化，
  其他语言由生成器默认补齐英文。
- 新增 `LauncherUpdateSettingsViewTest`，校验分组标题和两个按钮文案。

---

## 2026-12-05 L0.5 发布链路加固

基线：`ecb44d1`。把发布收敛到 `Build` 的单一 release job，避免两个平台各自创建 release：

- `v*` tag 现在触发 `Build`，Linux/Windows 全量测试通过后才打包；tag 运行不再被并发设置取消。
- `Package Linux` / `Package Windows` 只上传平台 artifact，不再直接创建或覆盖 GitHub Release。
- 手动打包版本号改为必填且无默认值，移除空值兜底为 `1.0.0` 的路径。
- release job 校验 tag 指向 `GITHUB_SHA`、版本严格大于已有最高 `v*` tag、同名 release 不存在；
  重复发布默认失败，只有从 tag 手动运行 `Build` 并设置 `force_release=true` 才允许覆盖资产。
- release 先以 `--latest=false` 创建，资产和回读的 `SHA256SUMS-*.txt` 校验通过后才标记 latest。
- 新增上传后重新下载校验和并与本地 `cmp` 的步骤；两个 Package workflow 仍各自执行
  `smokeTestPackagedApp`。

验证：三个工作流通过 `actionlint`；YAML 解析通过；临时 Git 仓库验证 `sort -V` 单调比较
接受 `1.10.1 > 1.10.0`、拒绝 `1.9.5 < 1.10.0`。实际 Release 行为需在下一次 tag 运行中验收。

---

## 2026-12-04 后端 instance 分包

基线：`31d2f72`。为降低 `backend/instance` 单包类数量，按后端领域拆分：

- `instance/name`：实例名规则、校验结果和异常。
- `instance/layout`：FULL/NONE 隔离、游戏目录布局和目录扫描 DTO。
- `instance/install`：版本安装器、版本 staging、实例锁、共享库事务和已安装版本。
- `instance/content`：实例检查、环境解析、Mod/资源包/存档模型与元数据服务。

前后端引用和测试同步迁移到新包；未改变安装、扫描或内容管理行为。

---

## 2026-12-04 前端 view 分包

基线：`31d2f72`。为降低 `front/view` 单包类数量，按功能域拆分：

- `view/common`：页面生命周期、侧栏契约、`LaunchSettings`、布局/焦点/版本比较工具。
- `view/home`：主页、启动表单、日志面板、启动状态和错误对话框。
- `view/download`：下载页、版本列表/设置、进度页和下载请求。
- `view/content`：Mod/光影/资源包/地图搜索、详情和布局。
- `view/instance`：实例列表/详情、游戏位置、实例账号、存档和资源包管理。
- `view/settings`：设置页及其游戏、Java、下载、账号、外观、关于子页。
- `view/tasks`：任务中心。

`MainView` 保留在 `view` 根包作为应用壳层。跨子包使用的类与成员改为 `public`，
测试同步迁移到对应子包；逻辑和界面行为未改变。验证：前端测试与全量测试通过。

---

## 2026-12-03 文档全量同步（05efb1a）

基线：`05efb1a`。本轮只更新文档，不改变代码行为：

- 现状类 design 文档、README、TODO 与 HANDOFF 统一到 `05efb1a`。
- 同步 `CAMLVersion` L0：版本号读取、`-D` 覆盖、回退、打包默认 `dev`、
  四处出口同源和 1 个版本模块测试类。
- 同步异常退出链路：六类退出分类、最近 200 行规则分析、异常退出遮罩卡片、
  打开实例 `logs` 目录，以及已知 Forge early display 日志噪声处理。
- 同步 Linux 五加载器真实客户端冒烟已通过；原版、Windows、中文/空格路径和多 Java
  版本矩阵仍待验证。
- 更新测试规模为 137 个测试类、605 个测试方法；行覆盖 Backend 75.2%、
  Front 13.7%、Language 99.4%、CAMLVersion 80.4%。
- `roadmap.md` 保持唯一未实现清单：崩溃分析为“部分”，版本号 L0 为“已完成”，
  其余更新/签名/诊断项按现状分级。

`DANGER.md` 与 `DIFFER.md` 保留为历史审计快照，不作为当前实现状态依据。

---

## 2026-12-03 崩溃规则分析

基线：`3a1b952`。为异常退出增加基于最近日志的崩溃规则分析：

- 新增 `CrashFinding`、`CrashAnalysis` 和 `CrashAnalyzer`；`GameExit` 携带结构化分析结果。
- 当前规则覆盖内存不足、Java/JVM 不兼容、JVM 启动失败、Mod 缺失/冲突、加载器或 Mixin 失败、
  OpenGL/图形、权限、无效路径和未知原因。
- `HomeController` 在异常退出时把规则结论追加到日志面板；正常退出和用户停止不分析。
- 补充中英文文案与 `CrashAnalyzerTest`；规则基于 `GameProcess` 已有的最近 200 行输出。
- 前端新增异常退出遮罩卡片，显示实例、退出原因和分析结论，并提供“关闭”与“打开日志”；
  日志目录由后端按实例隔离/整合包规则解析，前端不直接访问文件。
- 崩溃报告文件采集、完整修复建议和脱敏诊断 ZIP 仍未实现，统一记录在 roadmap。

验证（当时）：`./gradlew test` 通过；136 个测试类、593 个测试方法，0 failure / 0 error / 0 skipped；
JaCoCo 行覆盖约为 Backend 75.2%、Front 13.7%、Language 99.4%。

---

## 2026-12-03 文档与 roadmap 对齐

基线：`3a1b952`。本轮只更新文档，不改变代码行为：

- `roadmap.md`：退出分类改为已完成；崩溃分析拆为独立未实现项；补充 Linux 五加载器真实客户端冒烟、
  OptiFine/Forge early display 日志噪声、退出分类回归测试和 JavaFX 交互覆盖率。
- `Implement.md`：删除与 roadmap 重复的未实现清单和旧版更新方案正文，修正失效的
  `version-and-update.md` 链接，统一指向 `roadmap.md` / `version.md`。
- `ui.md`、`version-download-and-launch.md`、`runtime.md`：只保留真正的设计取舍，功能缺口链接 roadmap。
- `package.md`：记录 Linux 五加载器真实客户端冒烟已通过，以及 OptiFine 日志中 Forge
  `fmlearlydisplay` 的 `glBindTexture(non-gen name)` 上游噪声不影响通过。
- `version.md`：更新基线并补 roadmap 链接。
- `TODO.md`：更新基线、真实客户端冒烟状态和测试矩阵。
- 现状类 design 文档统一更新为 2026-12-03 / `3a1b952`。

验证（当时）：`./gradlew test` 通过；135 个测试类、578 个测试方法，0 failure / 0 error / 0 skipped；
JaCoCo 行覆盖约为 Backend 75.1%、Front 13.8%、Language 99.4%。

---

## 2026-12-03 游戏退出分类

基于 `8be1a4c`，新增后端退出分类：

- `GameExit` / `GameExitType` 定义正常退出、用户停止、JVM 启动失败、游戏崩溃、权限错误和未知退出。
- `GameProcess` 保留最近 200 行输出，记录用户停止标记和启动阶段；`GameExitClassifier` 在退出时结合退出码及日志特征分类。
- 日志特征包括崩溃报告、Forge/Fabric 错误屏、关闭日志和启动完成标记；权限错误优先于普通 JVM/崩溃判断。
- `ProcessListener.onExit(GameExit)` 为新增回调，默认桥接旧的 `onExit(int)`，现有监听器无需改动。
- `HomeController` 按类型显示本地化状态和日志，并只把异常退出标记为失败；`launchActive` 防止极快退出后又被启动成功回调设回 RUNNING。
- 新增 `GameExitClassifierTest` 与假客户端崩溃进程测试。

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

结果为 `BUILD SUCCESSFUL`；测试产物统计 135 个测试类、578 个测试方法，0 failure / 0 error /
0 skipped。最近一次 JaCoCo 行覆盖约为 Backend 75.1%、Front 13.8%、Language 99.4%。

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
- **现象**：应用退出时 `shutdownNow()`，但已排队的 `Platform.runLater` 回调仍会调用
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
  出现在目录名里时会替换错），以及 `pageSize=10000` 的全量历史抓取。**已在「CurseForge 文件列表抓取加固」轮次修复。**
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

---

## 2026-12-02 crimson：文档同步（实例页现状与待新增能力）

### 0. 范围与验证

触发原因：全项目检查发现两类文档脱节——**实例页相关代码早已完成，但 `Implement.md`
仍写着“实例页当前为空白占位”**；以及“尚未实现”清单没有覆盖检查中确认的实际缺口
（实例删改、存档写操作、截图、服务器列表、`CAMLUI` 无测试等）。本轮**只改文档，不改代码**。

验证方式（单次、非并行运行）：

```powershell
.\gradlew.bat test --console=plain --no-daemon
```

结果：`BUILD SUCCESSFUL`；按 `*/build/test-results/test/TEST-*.xml` 累加为
**133 个测试类 / 559 个测试方法 / 0 failure / 0 error / 0 skipped**
（`CAMLBackend` 100 类、`CAMLFront` 32 类、`CAMLLanguage` 1 类；`CAMLUI` 为 `NO-SOURCE`）。
此前文档写的是 132/554 和 131/553，均低于实际值，本轮统一改为 133/559。

### 1. 已实现但此前未记入文档

| 能力 | 代码位置 | 补记位置 |
|---|---|---|
| 实例页游戏位置侧栏 + 添加游戏位置表单 | `InstancesView`（`CamlSideNav` + 遮罩表单 + `DirectoryChooser`） | README 已实现表、`Implement.md` §4.1、`architecture.md` §7 |
| 实例列表 / 实例详情（设为当前、打开文件夹、绑定账号） | `InstanceListView`、`InstanceDetailView`、`InstanceAccountView` | 同上 |
| 实例存档管理（只读：世界名 + 文件夹名 + 打开文件夹） | `ManageSavesView`、`InstanceDetails.saves()` | README 已实现表、`ui.md` §8.2、`architecture.md` §7 |
| 后端 `modpack` 包 | `CAMLBackend/.../modpack/` | README 结构树、`architecture.md` §3 |
| 后端 `mod` / `language` / `log` / `error` / `io` 包与 `optifineBridge` 源集 | 对应包目录与 `CAMLBackend/build.gradle.kts` | README 结构树 |
| 前端 `task/`（`AsyncTaskHandle`、`DownloadTask`、`DownloadTelemetry`）与 `text/UiText` | `CAMLFront/.../task`、`.../text` | README 结构树 |

同时修正结构树中的名字错位：旧文档把管理入口写成 `ManageInstancesView`、把 Mod 管理写成
`InstanceModManagementView`；实际是 `InstanceManagementView`（入口）与
`ManageInstancesView`（Mod 启停与更新）。另补齐 `ModChoice`、`ModViewSupport`、
`ModDownloadLayout`、`VersionCategory`。

### 2. 记为“待新增”的能力

以下不是缺陷，而是本轮检查确认的**功能空白**，已写入 `README.md` 的“尚未实现”、
`Implement.md` §7、`architecture.md` §10 和 `ui.md` §14：

- 实例删除 / 重命名 / 复制 / 导出；本地整合包导入。
- 存档删除 / 备份 / 导入；截图管理（`screenshots`）。
- 服务器列表管理与服务器直连、quick play。
- 游戏运行中的停止按钮（后端 `GameProcess.stop()` 已具备，前端未接入）。
- 启动器隐藏 / 保留 / 关闭策略；崩溃分析与实例修复向导。
- 下载任务的暂停 / 继续 UI（自动断点续传已存在）。
- 内容寻址缓存；`settings.properties` schema 版本化；`BackendError.code()` 枚举化。
- `CAMLUI` 组件库单元测试（当前 `:CAMLUI:test` 为 NO-SOURCE）。

### 3. 本轮仍未处理的已知隐患

检查中确认、但本轮按“只做文档”的约定**未修改代码**，继续保留在
`architecture.md` §10 与本文件上一轮的“未实施项”中：

- `CurseForgeClient` 的 `FILE_PAGE_SIZE = 10_000` 全量抓取分页。
- `CurseForgeClient.downloadUris` 用 `downloadUrl.replace(fileName, encodedName)` 做全局替换，
  文件名出现在目录名里时会替换错。
- `CAMLFront` 声明了 `javafx.fxml` 模块但仓库没有 `.fxml` 文件，属可清理的死依赖。

这些需要独立提交 + 回归测试，不在文档同步的范围内。

**前两项已在下一轮「CurseForge 文件列表抓取加固」中修复，`javafx.fxml` 死依赖仍未处理。**

---

## 2026-12-02 crimson：CurseForge 文件列表抓取加固

### 0. 范围与验证

触发原因：详情页打开 CurseForge 项目时会用 `pageSize=10000` 抓取全部历史文件，遇到上千文件的
项目会产生大量串行请求；依赖名查询不分批；下载地址用字符串全局替换；项目详情没有缓存。

验证方式（单次、非并行运行）：

```powershell
.\gradlew.bat :CAMLBackend:test --console=plain --no-daemon
```

结果：`BUILD SUCCESSFUL`。新增 `CurseForgeFileListTest` 6 个用例，覆盖分页、依赖名批量、
下载地址末段替换、CDN 低位补零、缓存命中与 TTL=0 禁用缓存。

### 1. 修复内容

| 问题 | 位置 | 修复 |
|---|---|---|
| 文件列表按 `pageSize=10000` 请求，服务端仍会收敛到较小上限 | `CurseForgeClient` | 改为 `FILE_PAGE_SIZE=50`，按实际返回条数推进 `index`；新增 `MAX_FILE_PAGES=200`，超出截断并 `WARN` |
| 依赖名查询把所有 `modIds` 塞进一个 POST | `CurseForgeClient.fetchModNames` | 按 `API_BATCH_SIZE=100` 分批；单批失败只回退为 `modId`，不影响详情页 |
| `downloadUrl.replace(fileName, …)` 全局替换 | `CurseForgeClient.downloadUris` | 原地址保留；只在 URL 路径最后一段确实是文件名时替换，目录段不动 |
| CDN 回退 `fileId % 1000` 未补零 | `CurseForgeClient.downloadUris` | 低位补足三位（如 `1000/001`）；地址为空或全部无法解析时才回退 |
| 每次打开详情页都全量重拉 | `CurseForgeClient.project` | 实例级缓存：5 分钟 TTL、最多 64 项、访问顺序淘汰；测试可注入 TTL |

### 2. 行为与影响面

- 详情页首次打开仍然抓取全部历史文件，但请求数和单页体积显著下降；重复打开命中缓存。
- 依赖名查询失败不再导致整个详情页失败，依赖名回退为数字 `modId`。
- 下载候选地址从“只有一个被全局替换过的 URL”变为“原始 URL + 末段编码变体 + 可用时的 CDN 回退”。
- 公网 API 的返回结构未变，前端无需改动。

### 3. 未实施项

- 详情页仍是全量抓取，尚未改为按 `gameVersion`/`modLoaderType` 的服务端过滤懒加载；
  这需要拆分 `ModProjectDetail.files` 并改造 `ModDetailView` 的筛选与分组。
- `CAMLFront` 的 `javafx.fxml` 死依赖仍未处理。

---

## 2026-12-02 crimson：更新机制方案讨论（未实施）

### 0. 起因与范围

用户提出：本项目是否缺少用户端版本管理——使用旧版的用户无法得知并升级到新版本。
本轮**只做核查、方案与文档**，不改任何代码。核查对象为 `CAMLBackend.VERSION`、
`LaunchPlaceholders`、`CAMLBackend/build.gradle.kts`、`gradle/packaging.gradle.kts`、
`.github/workflows/package-{linux,windows}.yml`、
`README.md` 的“发布包不做代码签名”以及全仓库的 HTTP 客户端。

结论：问题成立，且比“只能提示不能自动更新”更严重——**客户端连自己是哪个版本都不知道**。

### 1. 核查结果

| 事实 | 位置 | 说明 |
|---|---|---|
| 应用内版本硬编码 `1.0-SNAPSHOT` | `CAMLBackend.VERSION`、`LaunchPlaceholders.LAUNCHER_VERSION` | 关于页（`AboutSettingsView` 读 `status.version()`）与游戏内 `-Dlauncher_version` 都取这个值 |
| 打包版本号不进应用 | `packaging.gradle.kts` 的 `camlVersion` → jpackage `--app-version`、deb/rpm `Version:` | 只影响包名与安装器元数据 |
| 版本注入通道未使用 | `CAMLBackend/build.gradle.kts` 的 `generateBuildProperties` | `caml.properties` 只写 `caml.curseforge.apikey.enc` 与 `caml.microsoft.clientId` |
| 无更新检查 | 全仓库唯一 `github.com/.../releases` 在 `AuthlibInjectorService` | 那是 authlib-injector 项目页链接，用于把用户带到浏览器 |
| 发布侧已可用 | `package-linux.yml` / `package-windows.yml` 的 `release` job | `v*` tag 上 `gh release create` + 上传 deb/rpm/exe/portable zip 与 `SHA256SUMS-linux.txt` / `SHA256SUMS-windows.txt`（由 `SHA256SUMS.txt` 改名） |
| release notes 无内容 | 两个 workflow 都用 `--notes "CAML $GITHUB_REF_NAME"` | 若更新提示要展示“更新了什么”，必须先改发布流程 |
| deb/rpm 无仓库 | README 让用户 `apt install ./xxx.deb` | 包管理器也无法升级 |
| 无代码签名 | README「发布包不做代码签名」 | 自更新在签名前不应实现 |
| 客户端 UA 硬编码 | `SourceAwareHttpClient`、`ModApiHttpClient` 的 `CAML/1.0` | GitHub API 强制 `User-Agent`，应带真实版本 |

### 2. 方案（写入 `architecture.md` 第 11 节）

分级实施，每级可独立发布：

- **L0 版本号可信**：`-PcamlVersion` 写入 `caml.properties`；`Version` 解析与数值比较；
  未发布构建回退 `dev` 并跳过检查；`User-Agent` 带版本。
- **L1 检查与提示**：后端 `update/` 查询 `releases/latest`，24 小时缓存、失败静默；
  关于页“检查更新”，顶栏非阻塞徽标；`updateCheckMode` 设置。
- **L2 下载校验与引导**：复用 `FileDownloader` 下载产物与 `SHA256SUMS-<platform>.txt`，
  校验后引导安装，**不做静默替换**。
- **L3 签名后自更新**：Windows 需 helper 替换运行中的文件，Linux 写 `/opt` 需 root。

关键约束已记录：不走下载源镜像（`SourceAwareHttpClient` 会按 BMCLAPI 改写 URL，
而 BMCLAPI 只镜像 Mojang）、GitHub 未认证限流 60 次/小时/IP、portable 无法自更新、
`releases/latest` 不返回 prerelease/draft、新增文案必须走翻译生成器。

### 3. 同步的文档

- `README.md`：新增「启动器版本与自更新（当前状态）」；“尚未实现”里把原本一条
  “启动器自更新和代码签名”拆成版本号注入 / 更新检查 / 下载校验 / 签名与自更新四条。
- `design/architecture.md`：新增第 11 节（现状核查表、版本号语义、L0–L3、约束、接口形态、
  测试要点）；“相关文档”顺延为第 12 节。
- `design/Implement.md`：§7 补齐三条更新相关缺口，新增 §7.1 记录实施顺序与发布侧前置依赖。
- `design/ui.md`：§14 补“关于页版本恒为 `1.0-SNAPSHOT`、无检查更新入口与徽标”。

### 4. 未实施与前置条件

- 本轮**没有任何代码改动**；L0–L3 全部待做。
- L1 若要展示更新说明，需先改两个 `Package` workflow 的 release notes 生成方式。
- L3 以前置条件“代码签名 + 明确升级路径（Windows helper、Linux 权限）”为准，不引入增量更新与遥测。

---

## 2026-12-02 crimson：L0 版本号方案定稿 + L0.5 发布加固（未实施）

### 0. 范围与决策

继续上一轮讨论，定稿 L0 规范并新增 **L0.5 发布链路加固**。本轮**只改文档，不改代码**。

用户确认的四点：

1. 采用**新模块** `CAMLVersion`（不是 backend 内的包）；
2. 版本号"提示框/文本框"按推荐方案：**只在 CI 提供 `workflow_dispatch` 输入框，构建期零交互**；
3. 发布加固**单独列为 L0.5**，不混进 L0；
4. 预发布采用 **A**：版本号永远纯数字，靠 GitHub `--prerelease` 标记表达；
5. **不打 tag 就默认不是发布包**（构建期回退 `dev`，R4 在无 tag 时静默跳过）。

### 1. L0 规范要点

- 新 leaf 模块 `CAMLVersion`，包名 `org.chs.camlauncher.version`，**零第三方依赖**；
  资源名 `caml-version.properties`（**不可**复用 `CAMLBackend` 的 `caml.properties`，
  否则两个 jar 同时挂在 `--module-path=$APPDIR` 时同名资源解析取决于类路径顺序）。
- 读取锚点必须在本模块内：命名（自动）模块的 `Class.getResourceAsStream` 只看本模块资源；
  放错模块会在安装版里稳定返回 `null` 并静默回退 `dev`，而 IDE 里一切正常。
  同一坑已记录在 `BundledLanguageResources` 的注释中。
- 构建期优先级 `-PcamlVersion` > HEAD `v*` tag > `dev`；运行期
  `-Dcaml.version` > 内置资源 > `dev`，并在 `latest.log` 记录来源。
- 四个出口同源：关于页（`AboutSettingsView`）、底栏（`MainView` 的 `footer.status`）、
  `${launcher_version}`、`User-Agent: CAML/<version>`（`SourceAwareHttpClient`、
  `ModApiHttpClient` 目前都硬编码 `CAML/1.0`）。
- `packaging.gradle.kts` 的 `camlVersion` 默认值 `1.0.0` 改为 `dev`，由已有
  `validatePackageVersion` 拦截"漏注入"；HEAD 有 tag 时校验 tag 与 `-P` 一致。
- `BackendStatus.version` 在 L0 保持 `String`，前端零改动；`Version` 解析与比较留到 L1。
- 明确不做：Gradle 构建期弹窗 / `readLine` 自动推版本。

### 2. L0.5 发布链路加固（新增）

核查出四个现状漏洞：

| # | 问题 | 后果 |
|---|---|---|
| V1 | release job 用 `gh release view \|\| create \|\| view` 后 `upload --clobber` | 同 tag 重跑**静默覆盖**已发布产物 |
| V2 | `concurrency` 的 `cancel-in-progress: false` | 同 tag 连推会排队，两次都发布 |
| V3 | `build.yml` 的 `on.push` 只含 `branches: '**'`，不含 tag | **tag 发布路径不跑测试**；README 声称的"Windows 用例先通过"在 tag 路径上不成立 |
| V4 | `gh release create` 默认 `--latest=true` | `releases/latest` 按 created_at 取最新而非 semver 最高，重建旧版本会让 L1 客户端永远收不到新版 |

建议校验：`workflow_dispatch` 输入必填并删掉 `default: 1.0.0` 与 shell 兜底；release 已存在即失败
（去掉 `--clobber`，重发需显式 `--force`）；版本单调性检查（`sort -V` 取最大值）；
`--latest=false`；tag 指向校验；tag 路径补跑测试。

### 3. 同步的文档

- `design/architecture.md`：§2 模块图与表格加入 `CAMLVersion`（规划中）；
  §11.2 扩写为 L0 定稿规范（来源优先级、R1–R8、四个出口、模块形态、登记清单、明确不做、验收标准）；
  §11.3 分级方案加入 L0.5 行与「L0.5 发布链路加固」小节（V1–V4 + 四层校验）；
  §11.4 增加"构建期零交互"；§11.5/§11.6 按 L0 / L0.5 / L1 分层。
- `README.md`：顶部模块说明加入规划中的 `CAMLVersion`；版本与更新章节补 L0.5 与 L0 的关键决定。
- `design/Implement.md`：§2 结构树加入 `CAMLVersion`；§7.1 改写为 L0 规范清单 + L0.5 清单 + 明确不做。

### 4. 本轮仍未实施

- 代码零改动：`CAMLVersion` 模块未创建，`caml.properties` / 打包默认值 / workflow 均未修改。
- 实施顺序建议：**L0 单独一个提交**（可独立发布与回滚）→ **L0.5 单独一个提交**（只动 workflow 与 Gradle 校验）。
- L0 落地时必须同步：`settings.gradle.kts`、`ArchitectureBoundaryTest` 第 6 条规则、
  README/architecture 的结构与模块表、`smokeTestPackagedApp` 的版本一致性断言。

---

## 2026-12-03 crimson：文档体系整理（README 精简 + 版本方案独立成文）

### 0. 范围

本轮**只改文档，不改代码**。目标是让 README 回到"介绍性入口"的定位，把实现细节、排障步骤和
未落地方案收进 `design/`，并消除同一份规范在多处重复维护的情况。

`README.md` 由 636 行缩减到 215 行。

### 1. 改动

| 文件 | 改动 |
|---|---|
| `README.md` | 重写为：简介 / 功能（按领域拆分的能力表 + 简短"尚未实现"）/ 模块级结构树 / 技术栈 / 构建与运行 / 打包与发布 / 主题与组件库 / 多语言 / 内容下载 / 版本与更新 / 文档索引；架构约束只保留一句并指向 `architecture.md` |
| `design/version-and-update.md` | **新建**。原 `architecture.md` 第 11 节整体移入（现状核查、L0 规范、L0.5 发布加固、L1–L3 分级、约束、接口形态、测试要点），正文保持原样，仅补一段状态说明 |
| `design/architecture.md` | 第 11 节收敛为一段状态摘要并指向新文档；§6.7 补"新增内置语言四处登记"清单；§2 与 §12 的引用同步指向新文档 |
| `design/package.md` | §3 补 JDK 解析顺序与 fail-fast 语义（显式 `-PcamlJdkHome` 必须合格、隐式候选按 PATH → `JAVA_HOME` → 工具链 → 常见目录）；新增 §12.5 真实客户端冒烟（自 README 迁入），后续小节顺延；§2 标注版本默认值的规划变更 |
| `design/Implement.md` | §7.1 与 §9 文档索引改为指向 `version-and-update.md` |
| `CONTRIBUTING.md` | 分支约定直接写进本文，去掉对 README 已删除的"协作约定"一节的引用；新增"文档分工"约定（README 只做介绍，规划中方案单独成文） |
| `design/change-log.md` | 修复一处既有乱码字符；新增本轮记录 |

### 2. 版本规则状态

打包版本**不从 Git tag 推断**；未显式传入 `-PcamlVersion` 时按 `dev` 处理。
该规则尚未实施（当前 `packaging.gradle.kts` 默认值仍是 `1.0.0`），L0/L0.5 的其余细则也仍会调整，
因此 `version-and-update.md` 保留原描述，只在开头标注"方案，未最终确认"。

### 3. 未实施项

- 代码零改动：`CAMLVersion` 模块、打包默认值、workflow 校验都未修改。
- `README.md` 中"尚未实现"与 `architecture.md` §10、`Implement.md` §7 仍需同步维护，
  三处清单存在重复，后续可考虑只保留 `architecture.md` 一处并让其余链接过去。

---

## 2026-12-03 crimson：未实现清单集中 + 版本方案改名

### 0. 范围

继续上一轮的文档整理，**只改文档，不改代码**：

1. `design/version-and-update.md` 改名为 `design/version.md`；
2. 原先分散在六份文档里的「尚未实现 / 已知限制」清单合并为 `design/roadmap.md`。

### 1. 改动

| 文件 | 改动 |
|---|---|
| `design/version.md` | 由 `version-and-update.md` 改名（`git mv`），内容不变；开头补一句指向 roadmap |
| `design/roadmap.md` | **新建**。按「实例与内容 / 游戏运行 / 账号 / Java / 下载缓存 / 版本更新 / 配置 / 界面 / 工程测试」九组整理，每项标「未开始 / 部分 / 不做」，并区分「计划中」与「有意的设计取舍」 |
| `README.md` | 「尚未实现」压缩为两行概述加链接，不再罗列条目 |
| `design/architecture.md` | §6.5、§10 的清单改为链接；文档索引补 roadmap |
| `design/Implement.md` | §7 清单改为链接，§7.1 只留 L0–L3 一句话摘要；索引补 roadmap 与 change-log |
| `design/ui.md` | §14 只保留界面自身的设计取舍，功能缺口指向 roadmap |
| `design/runtime.md` | §12 只保留 Java 相关的设计取舍，功能缺口指向 roadmap |
| `design/auth.md` | §10 保留安全边界与两条影响使用的说明，功能缺口指向 roadmap |
| `design/version-download-and-launch.md` | §21 改为设计取舍，功能缺口指向 roadmap |
| `CONTRIBUTING.md` | 文档分工新增「『尚未实现』只维护 roadmap 一处」，示例文件名同步为 `version.md` |

### 2. 约定

- 新增功能缺口一律写进 `roadmap.md`，其他文档只允许链接，避免同一条限制在五处出现不同说法。
- `roadmap.md` 保留「状态」列，`不做` 表示有意的设计取舍，避免以后被当成遗漏重新提出。

### 3. 未实施项

- 代码零改动，`roadmap.md` 里的条目都还是待办。

---

## 2026-12-03 crimson：L0 启动器版本号实施

### 0. 范围

实施 `version.md` §2 的 L0（版本号可信）。本节只记 L0，L0.5 与 L1–L3 仍未开始。

### 1. 代码改动

| 文件 | 改动 |
|---|---|
| `CAMLVersion/build.gradle.kts` | **新建**。`java-library`、零第三方依赖；`generateVersionProperties` 写 `caml-version.properties`（默认 `dev`，非法值直接失败） |
| `CAMLVersion/.../VersionInfo.java` | **新建**。`version()` / `userAgent()` / `source()`；类初始化期完成一次解析，任何失败都回退 `dev` |
| `CAMLVersion/.../BuildProperties.java` | **新建**。用本模块的类作读取锚点，读不到再用 context classloader 兜底 |
| `CAMLVersion/src/test/.../VersionInfoTest.java` | **新建**，11 个用例：正常值、`v` 前缀、空白、非法值、`-D` 覆盖、回退、UA 拼接、资源可读 |
| `settings.gradle.kts` | include `CAMLVersion` |
| `CAMLBackend/build.gradle.kts` | `api(project(":CAMLVersion"))` |
| `CAMLBackend` | 删除 `VERSION = "1.0-SNAPSHOT"`；`status()` 与启动日志改用 `VersionInfo`，并记录 `Version source: <source>` |
| `LaunchPlaceholders` | 删除 `LAUNCHER_VERSION`，`${launcher_version}` 改取 `VersionInfo.version()` |
| 9 处 HTTP 客户端 | `User-Agent` 统一为 `VersionInfo.userAgent()`（`SourceAwareHttpClient`、`ModApiHttpClient`、`AuthlibInjectorService`、`YggdrasilClient`、`OptiFineService`、`JavaDownloadService`、`VersionManifestService`、`ForgeService`、`NeoForgeService`） |
| `ArchitectureBoundaryTest` | 新增 `versionModuleIsALeaf`（第 6 条规则） |
| `gradle/packaging.gradle.kts` | `camlVersion` 默认值改 `dev`；`validatePackageVersion` 失败时给出可复制的命令与 tag 对应关系；`smokeTestPackagedApp` 增加 app-image 版本一致性断言 |
| `.github/workflows/package-{linux,windows}.yml` | 冒烟步骤显式传 `-PcamlVersion=<解析出的版本>` |

### 2. 行为变化

- `:CAMLFront:run`、IDE、`build`：应用内版本为 `dev`，不报错。
- `package*` 不带 `-PcamlVersion`：构建失败（`dev` 过不了校验），报错含示例命令。
- `package* -PcamlVersion=1.2.3`：包内 `caml.version=1.2.3`，关于页、底栏、`${launcher_version}`、9 处 `User-Agent` 全部为 `1.2.3`。
- `-Dcaml.version=9.9.9`：覆盖生效，`latest.log` 记录来源为 `system-property`。
- 本地 HEAD 有 `v*` tag 不再影响构建（Gradle 不读 tag）。

### 3. 命名冲突与处理

`org.chs.camlauncher.version.VersionInfo` 与后端原有的 `org.chs.camlauncher.backend.metadata.model.VersionInfo`（版本 JSON 记录）同名。`VersionManifestService` 已经 `import` 后者，因此该文件改用全限定名调用 `org.chs.camlauncher.version.VersionInfo.userAgent()`，其余文件正常 import。

### 4. 验证

```powershell
.\gradlew.bat :CAMLVersion:test
.\gradlew.bat test
```

- 全量测试（当时）：136 个测试类、590 个测试方法，0 failure / 0 error / 0 skipped（`CAMLBackend` 104 类 / `CAMLFront` 30 类 / `CAMLLanguage` 1 类 / `CAMLVersion` 1 类）。
- 构建期注入：不带 `-P` 时 `caml.version=dev`；`-PcamlVersion=1.2.3` 时为 `1.2.3`；`-PcamlVersion=1.0.0-beta` 直接构建失败。
- 运行期取值：`VersionInfo` 探针输出 `version=1.2.3 source=bundled ua=CAML/1.2.3`；加 `-Dcaml.version=9.9.9` 后为 `version=9.9.9 source=system-property ua=CAML/9.9.9`。
- 打包装配：`:CAMLFront:installDist` 的 `lib/` 已包含 `CAMLVersion-<project.version>.jar`，jar 内 `caml-version.properties` 为传入的版本号。

### 5. 未实施项

- `.github/workflows` 发布侧加固（V1–V4）、更新检查、下载校验与签名后自更新仍未开始。
- `AboutSettingsViewTest` 仍用字面量 `"1.0-SNAPSHOT"` 作为夹具字符串，不影响断言；版本号展示由 `BackendStatus.version()` 决定。