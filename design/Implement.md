# CAML 当前实现情况

> 最后核对：2026-12-20。
> 未来能力见 [roadmap.md](roadmap.md)。

## 1. 总体状态

CAML 已覆盖一条可运行的完整链路：

```text
初始化 → 版本清单/JSON → 原版/loader 安装 → Java 选择 → 账号
→ 资源/natives → classpath/参数 → 子进程 → 日志/退出/崩溃分析
```

同时具备：实例内容管理、Mod/光影/资源包/地图、Modpack、主题、11 种语言、任务中心、
更新检查、Linux/Windows 打包，以及 AUR `caml-launcher-bin` 的预发布文件与 CI 构建校验。

## 2. 工程结构

- 五模块：Backend、Build、UI、Language、Front；`CAMLBuild/build-logic` 提供版本属性注入、
  构建属性和打包 convention plugin。
- Java 25 toolchain；Gradle 9.8.2；JavaFX 25.0.3。
- 158 个测试类、729 个方法；JaCoCo 覆盖率需在 MVVM 重构后重新统计。
- ArchUnit 固化模块边界和前端不直接文件/HTTP/进程；尚未固化后端包无环或前端契约白名单。

## 3. 后端能力

| 领域 | 已实现 |
|---|---|
| API | `CAMLBackend` 组合根 + 七个 facade + `BackendStatus` |
| 元数据 | manifest 缓存、版本 JSON SHA-1、规则、继承、参数、libraries、assets、Log4j |
| 下载 | 候选源、重试、单流/分片、Range、续传、取消、并发、SHA-1/MD5、临时文件 |
| 安装 | 原版、Fabric、Quilt、Forge、NeoForge、OptiFine、Modpack、staging、实例锁、短时共享库写事务、读租约、安装聚合启动恢复、无哈希 installer 写盘前确认 |
| 启动 | LaunchPlan、classpath、JVM/游戏参数、占位符、natives、virtual assets、argfile/manifest 回退 |
| 进程 | 工作目录、环境变量、合并 stdout/stderr、整段输出流式分析、退出码/信号映射、崩溃规则、3 秒强杀 |
| 账号 | 离线、Microsoft、Yggdrasil、authlib-injector、多角色、实例账号、加密存储、损坏恢复 |
| Java | 扫描缓存、手动/禁用、托管下载、版本建议、最接近运行时；游戏自动选择排除启动器 JDK |
| 实例 | 游戏位置、实例列表/详情、Mod/资源包/存档、实例账号、内容锁 |
| 内容 | Modrinth/CurseForge 搜索/详情/依赖/下载、地图、Modpack |
| Mod 状态与事务 | 目录级显式状态（规范化绝对 `modsDirectory` + 基础文件名）、NONE/FULL/整合包强制 FULL、旧 `disabledMods` 兼容与处理历史、启停与更新文件事务、失败回滚、匹配文件名无损往返校验；当前无自动迁移触发链路 |
| 设置 | properties、窗口状态、游戏位置、并发、解压限制、语言、主题、Java |
| 主题 | `coffee`/`night`、外部 CSS、迁移、默认 `night` |
| 语言 | 11 种、生成器、四种回退模式、后端 `LanguageService` |
| 日志 | 启动器 `latest.log`、失败归档；游戏 `latest.log`/`debug.log`、崩溃报告和 `hs_err_pid` 作为诊断证据 |
| 更新 | GitHub latest、24 小时缓存、AUTO/MANUAL、提示遮罩；无更新包下载/自更新；AUR 发布后由用户通过 AUR helper 更新 |

Mod 状态与更新事务的当前边界：

- 管理页单个 Mod 更新已经进入 `DownloadTask` 受管六态任务；`ModUpdateRequest` 保存不可变请求，
  `ContentInstallTarget` 冻结安装目标，`ModUpdateKey` 负责前端活动操作去重，页面重建后重新观察活动任务。
- 目录级 Mod 状态已用于正式扫描、启停和更新；NONE/FULL 与整合包强制 FULL 使用实际目录身份。
- 旧 `disabledMods` 继续按实例键兼容读取，`modStateMigrationHistory` 排除已处理记录；显式
  `modStateSnapshot` 键可以覆盖配置层旧记录，但不会自动移除物理 `.disabled` 后缀。
- 启停由 `ModToggleTransaction` 使用受保护的文件移动、身份复核与必要硬链接凭据；更新由
  `ModUpdateTransaction` 使用 staging、唯一源备份、目标发布与失败回滚。两者不是同一套 staging 机制，
  且文件与配置更新不是断电原子数据库事务。
- 已具备严格迁移规划、磁盘观察、收集与持久化基础设施，但 `ModStateMigrationCoordinator` 当前没有自动
  生产触发链路，不能将旧配置描述为已自动迁移。
- 详细实现和允许的边界见 [architecture.md](architecture.md#目录级-mod-状态身份) 与
  [version-download-and-launch.md](version-download-and-launch.md#51-前端受管下载入口与目标快照)。

## 4. 前端能力

- `CAMLApplication`：初始化、窗口、主题、语言、关闭。
- `MainViewModel`：共享启动状态、子 ViewModel、导航、崩溃通知和 installer 确认请求。
- `MainView`：顶栏导航、View 生命周期、页面宿主和全局遮罩绑定。
- 启动会话：后端 `GameSessionManager` 维护多实例会话及 STARTING/LAUNCHING/RUNNING 和终态；
  不同实例可并行，所有后端启动入口强制同实例单飞。前端通过 `HomeViewModel` 消费只读投影，
  `sessionId` 贯穿进程回调、退出、崩溃和语言重建。
- 页面：主页、下载、内容、实例、设置、任务。
- ViewModel：`HomeViewModel` 启动、`InstancesViewModel` 实例路由、`DownloadsViewModel` 安装与任务、
  `SettingsViewModel` 设置、`AccountViewModel` 账号；`FrontendServices` 提供后端与线程池。
- 任务：`AsyncTaskHandle`、`DownloadTask`、`DownloadTelemetry`。
- 管理页单个 Mod 更新使用 `DownloadTask` 受管六态任务，页面重建后恢复活动任务观察；旧
  `InstanceContentViewModel.updateInstanceMod`、`DownloadsViewModel.downloadMod`/`downloadContent`/
  `installModpack` 等 `AsyncTaskHandle` 兼容入口仍保留，不与正式管理页混同。
- 文本：`UiText` 只显示后端最终文案。
- UI：CAMLUI 控件、主题令牌、缩放、焦点、任务中心。
- 崩溃卡片：由 `MainView` 全局遮罩承载，跨页面显示并在语言重建后恢复；提供打开游戏日志、
  崩溃报告目录、启动器日志，使用退出通知中的实际游戏数据目录。
- 崩溃兜底窗口：`FrontendCrash` 作为 JVM 默认未捕获异常处理器去重、限流并写 `[FATAL]` 日志；
  `init()`/`start()` 的启动期失败由 `CAMLApplication` 显式捕获并交给独立 `CrashWindow`，
  语言表未就绪时由 `CrashText` 使用内置中英文。`init()` 阶段阻塞等窗口关闭（300 秒上限）。

已知缺口：状态/退出消息仍保存预格式化文本、停止按钮、设置回滚、
`AsyncTaskHandle` 尚未完整绑定页面作用域、更新按钮动作、跨页启动失败提示、崩溃诊断 ZIP/脱敏/重试、崩溃报告结构化解析、
内容下载详情页、日志/遥测上限、部分无障碍。下载配置由每个后端独立的 `DownloadPolicyStore`
管理，提交/入队时捕获 `DownloadTaskSnapshot` 并沿版本、Loader、整合包、内容与启动链路显式
传递；旧入口仅读取兼容默认值。前端所有 `runDownload` 操作仍共用一个单线程队列。

## 5. 多语言

- 11 个 locale：`zh_cn`、`zh_tw`、`en_us`、`fn_cn`、`ja_jp`、`ko_kr`、`fr_fr`、
  `de_de`、`ru_ru`、`la_la`、`bo_cn`。
- 每套 JSON 由 generator 产出，键集合一致。
- 运行时加载、检测、回退、格式化在 `CAMLBackend.language`。
- 新增语言需要登记生成器、`BUNDLED_LOCALES`、后端名称表和测试生成器列表。

## 6. 测试与验证

```bash
./gradlew test
./gradlew :CAMLBackend:test
./gradlew :CAMLFront:test
./gradlew :CAMLLanguage:test
./gradlew :CAMLBackend:realClientSmoke
./gradlew packageLinux --configuration-cache -PcamlVersion=1.2.3
./gradlew packageLinuxArchive -PcamlVersion=1.2.3
```

已覆盖：规则、继承、参数、classpath、下载校验、取消、staging、安装锁顺序、共享库短事务、
读租约与恢复、跨资源发布失败与启动恢复、loader 重试、账号恢复、Java 建议、退出分类、原生信号映射、
磁盘证据、崩溃规则、前端布局/焦点/任务、语言一致性。

缺口：installer 缺失哈希、symlink、真实断电故障注入、下载配置并发切换压力测试、
并发 refresh、Java 下载取消/解压上限、
更新包校验/自更新、Linux 包管理器更新、AUR 实际上传（注册关闭）、前端设置回滚、
真实客户端矩阵。

## 7. 构建与运行

```bash
./gradlew :CAMLFront:run
./gradlew packageLinux -PcamlJdkHome=/path/to/zulu-25 -PcamlVersion=1.2.3
./gradlew packageLinuxArchive -PcamlJdkHome=/path/to/zulu-25 -PcamlVersion=1.2.3
./gradlew :CAMLLanguage:generateTranslation
./gradlew :CAMLBackend:generateVersionProperties
```

AUR 文件由 `packaging/aur/update-aur.sh` 渲染，CI 在 Arch 容器中执行 `makepkg` 并上传
`caml-aur-package` artifact；AUR 注册关闭期间不会实际上传。

## 8. 文档索引

- [architecture.md](architecture.md)
- [version-download-and-launch.md](version-download-and-launch.md)
- [auth.md](auth.md)
- [runtime.md](runtime.md)
- [ui.md](ui.md)
- [package.md](package.md)
- [version.md](version.md)
- [change-log.md](change-log.md)
- [roadmap.md](roadmap.md)
