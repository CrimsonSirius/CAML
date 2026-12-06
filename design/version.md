# CAML 启动器版本与更新

> 本文于 2026-12-03 自 `architecture.md` 第 11 节移出。**L0、L0.5 与 L1 的检查、模式与提示遮罩已实施**；
> L1 剩余能力与 L2–L3 仍是方案。
> 最后核对时间：2026-12-06；基线提交：`1af5292`。
> 未实现状态汇总见 [roadmap.md](roadmap.md)。

**状态**：§2（L0）、§3.1（L0.5）、L1 更新检查模式、启动/手动检查、失败状态、提示遮罩
与“诊断覆盖时跳过检查”已落地；顶栏更新徽标、更新包下载与 L2–L3 仍是方案，不在其它文档另立规则。

已确认的方向：

1. **打包版本不从 Git tag 推断**。Gradle 不执行任何 git 命令；版本只由 `-PcamlVersion=<版本>`
   注入，未显式传入时按 `dev` 处理。
2. **tag 只属于 CI**：CI 在 `v*` tag 触发时从 `GITHUB_REF_NAME` 解析版本并传给 `-PcamlVersion`；
   本地构建与打包都不读 tag。
3. `CAMLVersion` 是 leaf 模块，应用内版本与打包版本同源。

### 实施记录（2026-12-03，L0）

| 落地项 | 位置 |
|---|---|
| leaf 模块与构建期生成 | `CAMLVersion/`、`:CAMLVersion:generateVersionProperties` |
| 取值优先级与回退 | `VersionInfo.version()` / `source()` / `userAgent()` |
| 四处出口同源 | `BackendStatus.version()`、`${launcher_version}`、9 处 `User-Agent` |
| 打包默认值改 `dev` | `gradle/packaging.gradle.kts` 的 `packageVersion` |
| 打包失败时给出可复制命令 | `validatePackageVersion` |
| app-image 版本一致性断言 | `smokeTestPackagedApp` |
| CI 冒烟传同一版本号 | `.github/workflows/package-{linux,windows}.yml` |
| leaf 边界规则 | `ArchitectureBoundaryTest.versionModuleIsALeaf` |
| 单测 | `CAMLVersion` 的 `VersionInfoTest`（11 例） |

### 实施记录（2026-12-05，L0.5）

| 落地项 | 位置 |
|---|---|
| tag 先跑全量测试再打包发布 | `.github/workflows/build.yml` 的 `push.tags`、`build` 与 package job |
| 单一 release job | `.github/workflows/build.yml` 的 `release` |
| 手动打包版本必填且无默认值 | `.github/workflows/package-{linux,windows}.yml` |
| 重复 release 默认失败，显式 force 才允许覆盖 | `Validate release` 与 `force_release` 输入 |
| 版本单调性与 tag 指向校验 | `Validate release` 的 `sort -V` 与 `git rev-parse` |
| `latest` 显式控制 | `gh release create --latest=false` 后校验成功再 `gh release edit --latest` |
| 上传后回读校验和 | `Verify uploaded checksums` |

### 实施记录（2026-12-05，L1 检查与提示）

| 落地项 | 位置 |
|---|---|
| GitHub latest release 查询 | `CAMLBackend/src/main/java/org/chs/camlauncher/backend/update/UpdateService.java` |
| 最近发布版本、当前版本和比较结果 | `update/UpdateCheckResult.java` |
| 后端 facade | `api/BackendUpdate.java` 与 `CAMLBackend.update()` |
| 24 小时成功结果缓存 | `~/.caml/cache/update.json` |
| 设置页检查按钮与右侧状态 | `LauncherUpdateSettingsView` |
| AUTO / MANUAL 持久化模式 | `UpdateCheckMode`、`SettingsService.updateCheckMode()` |
| AUTO 启动检查一次 | `CAMLApplication.start()` → `MainView.checkForUpdatesOnStartup()` |
| 新版本遮罩卡片 | `LauncherUpdateSettingsView.showUpdateAvailable()` |
| 404/无 release、403、超时、坏 JSON 都进入失败状态 | `UpdateServiceTest` + 设置页状态测试 |

### 实施记录（2026-12-06，L1 收尾与发布侧加固）

| 落地项 | 位置 |
|---|---|
| 版本解析与数值比较下沉到 leaf 模块 | `CAMLVersion` 的 `Version`（`parse` / `compareTo`），`VersionInfo.normalize` 与 `UpdateService` 共用 |
| `-Dcaml.version` 诊断覆盖时跳过更新检查（R5） | `UpdateService.checkForUpdate()` 返回 `UpdateCheckResult.Status.SKIPPED`，不发起请求、不写缓存 |
| 非发布构建的版本号集中解析 | `.github/next-version.txt` + `build.yml` 的 `identity` job |
| 分支产物不再自称 `1.0.0` | 两个 Package workflow 的非 tag 路径改用调用方版本号，缺值时直接失败 |
| tag 指向校验改用检出后的 HEAD | `Validate release` 的 `git rev-parse HEAD`，并把 tag 类型与两个 SHA 写进 Run Summary |
| 产物文件名版本校验 | `Validate release` 断言每个包名都含本次 tag 版本号 |

## 1. 现状核查（L0 实施前）

| 事实 | 位置 | 后果 |
|---|---|---|
| 应用内版本号硬编码 `1.0-SNAPSHOT` | 原 `CAMLBackend.VERSION`、`LaunchPlaceholders.LAUNCHER_VERSION` | 关于页与游戏内 `launcher_version` 都不是真实版本 |
| 打包版本号只进包元数据 | `gradle/packaging.gradle.kts` 的 `camlVersion` → jpackage `--app-version`、deb/rpm `Version` | 应用无法知道自己是哪个发布版 |
| `caml.properties` 不含版本号 | `CAMLBackend` 的 `generateBuildProperties` 只写 CurseForge Key 与 Microsoft Client ID | 没有"应用版本"的注入通道 |
| 无任何更新检查 | 全仓库只有 `AuthlibInjectorService` 的 authlib-injector releases 链接 | 用户既得不到通知也无升级入口 |
| 发布侧已可用 | `Package Linux` / `Package Windows` 在 `v*` tag 上 `gh release create` + 上传产物与 `SHA256SUMS-<platform>.txt` | 新版信息已公开，客户端不读取 |
| `User-Agent` 不统一 | 9 处调用点、3 种字符串（`CAML/1.0` / `CAML Launcher` / `CAML`） | 接入 GitHub API 时无法按版本区分客户端 |
| 无 apt/dnf 仓库 | README 让用户 `apt install ./xxx.deb` | 包管理器也无法升级 |
| 无代码签名 | 见 `package.md`「发布包不做代码签名」 | 静默自更新会引入供应链风险 |

上表前四行与 UA 一项已由 L0 修复；更新检查、包仓库与代码签名仍未实施。

release notes 目前由 `gh release create --notes "CAML $GITHUB_REF_NAME"` 生成，
内容只有标题，**没有变更说明**；若要在更新提示里展示"更新了什么"，必须先改发布流程，
把 `change-log.md` 的对应轮次提炼进 release notes（或改用 release 正文维护）。

## 2. L0：版本号规范（已实施）

### 2.1 来源与优先级

**构建期**（决定打进包里的是什么）：

1. `-PcamlVersion=X` —— CI 与本地发布都走这里，必须匹配 `[0-9]+(\.[0-9]+)*`；
2. `dev` —— 以上都没有时的归属。打包任务拿到 `dev` 时由 `validatePackageVersion` 失败，
   **不显式提供版本号就不产出发布包**。

> Gradle 不读取 Git tag。`v*` tag 只在 CI 中作为发布触发与版本输入，由 workflow 解析成
> `-PcamlVersion`；本地浅克隆、无 tag、Windows 环境都不影响构建结果。

**运行期**（决定界面与游戏看到什么）：

1. `-Dcaml.version=X` —— 只用于诊断与排查；
2. 模块内 `caml-version.properties` 的 `caml.version`；
3. `dev`。

运行期实际来源（`system-property` / `bundled` / `fallback`）必须在 `latest.log` 记录一次，
否则出现 `dev` 时无法判断是"构建没注入"还是"`-D` 写错了"。`CAMLVersion` 零第三方依赖，
只暴露 `source()`；记录动作由 `CAMLBackend.start()` 在 `latestLogService.start()` 之后完成。

### 2.2 规则清单

| 规则 | 内容 | 落地位置 |
|---|---|---|
| R1 | **CI 中 tag 是发布版本来源**，`camlVersion` = tag 去前导 `v`；Gradle 不读 tag | CI |
| R2 | `camlRelease`（`1` / PR 号 / run number）只进包名与包 `Version:` 第二段，**永不参与应用内比较** | CI |
| R3 | 打包必须显式提供版本号；`packaging.gradle.kts` 默认值由 `1.0.0` 改为 `dev`，靠已有 `validatePackageVersion` 拦截 | Gradle |
| R4 | **Gradle 不做 tag 校验**；tag 触发的 workflow 只使用 tag 解析值，忽略 `workflow_dispatch` 输入 | CI |
| R5 | `-Dcaml.version` 只影响显示；L1 一旦检测到该属性被设置就跳过更新检查 | L1 |
| R6 | 版本号只含数字与点，**不含** build number / commit sha | 校验正则 |
| R7 | **同一 tag 不重发**，校验细则见 §3.1 L0.5 | CI |
| R8 | 预发布不用版本后缀，改用 GitHub 的 `--prerelease` 标记；版本号永远纯数字 | CI |

R4 的语义是"tag 路径不接受人工版本号"：tag 触发时版本只来自 `GITHUB_REF_NAME`，
`workflow_dispatch` 的 `inputs.version` 在该路径下不参与。不允许出现"tag 是 `v1.2.3`、
包里是 `1.1.0`"的情况，也不需要在 Gradle 里为此调用 git。

"打包必须 `-P`"与"无 tag 即 `dev`"是两条不同的规则，落地时不要混：

| 场景 | 期望 |
|---|---|
| `:CAMLFront:run` / IDE / `build` | `dev`，不校验 |
| `package*` 不带 `-P` | 构建**失败**（`dev` 过不了数字点正则） |
| `package*` 带 `-P` | 校验格式后出包 |

### 2.3 四个显示出口必须同源

L0 完成后，以下四处都由同一份取值决定，不得各自硬编码：

| 出口 | 位置 |
|---|---|
| 关于页 | `AboutSettingsView` → `BackendStatus.version()` |
| 底栏 | `MainView` 的 `footer.status` → `BackendStatus.version()` |
| 游戏参数 | `LaunchPlaceholders` 的 `${launcher_version}` |
| HTTP 头 | `VersionInfo.userAgent()`，统一为 `User-Agent: CAML/<version>` |

`User-Agent` 在 L0 之前并不统一，改造时必须一次改完，否则会出现"一半带版本、一半不带"：

| 当前值 | 调用点 |
|---|---|
| `CAML/1.0` | `SourceAwareHttpClient`、`ModApiHttpClient`、`AuthlibInjectorService`、`YggdrasilClient`、`OptiFineService` |
| `CAML Launcher` | `JavaDownloadService` |
| `CAML` | `VersionManifestService`、`ForgeService`、`NeoForgeService` |

`BackendStatus.version` 在 L0 保持 `String`（前端只做展示、不解析），L1 才考虑换成 `Version` 类型。

`project.version`（决定 `CAMLFront-1.0-SNAPSHOT.jar` 等产物名）**不联动**应用版本：
jar 名是构建产物命名，应用版本只看 `caml-version.properties`。改动 `project.version` 会牵动
jpackage 的 `app.classpath` 与打包脚本的 `frontMainJarName`，收益只有"名字好看"，不做。

### 2.4 `CAMLVersion` 模块形态

新建 leaf 模块，与 `CAMLLanguage` 对称：

```text
CAMLVersion/
├─ build.gradle.kts            java-library；零第三方依赖
└─ src/main/
   ├─ java/org/chs/camlauncher/version/
   │   ├─ VersionInfo.java     取值 + 优先级 + 回退 + UA
   │   ├─ Version.java         数字点版本号的解析与数值比较（L1 引入）
   │   └─ BuildProperties.java 包内工具：读资源、失败返回 fallback
   └─ resources/caml-version.properties   ← 构建期生成，勿手改
```

四条硬约束：

1. **资源名必须是 `caml-version.properties`，不能复用 `caml.properties`。**
   `CAMLBackend` 的 jar 里已有 `/caml.properties`（CurseForge Key 与 Microsoft Client ID）。
   两个 jar 同时挂在 `--module-path=$APPDIR` 时，同名资源解析到谁取决于类路径顺序。
2. **读取锚点必须在本模块内**（`VersionInfo.class.getResourceAsStream(...)`）。
   命名（自动）模块的 `Class.getResourceAsStream` 只看本模块资源；用 `CAMLBackend` 的类去读
   会稳定返回 `null` 并在安装版里静默回退 `dev`，而 IDE 里一切正常。同一条坑已记录在
   `BundledLanguageResources` 的注释里。同时保留 context classloader 兜底以支持 IDE / 单测。
3. **构建期生成任务住在本模块**，带 `outputs.upToDateWhen { false }`；
   `CAMLBackend` 那份 `generateBuildProperties` 继续只管密钥，两者互不依赖。
4. **不引日志依赖**。`VersionInfo` 只提供 `version()` / `userAgent()` / `source()`；
   把来源写进 `latest.log` 由 `CAMLBackend` 负责，leaf 模块保持零第三方依赖。

L0 阶段**只放**"读 + 优先级 + 回退 + UA"四件事：不解析、不比较、不含 channel 与更新源 URL。
`Version` 解析与数值比较属于 L1，理由是没有调用方的类型会成为死代码。

`VersionInfo` 不得在 `public static final String` 初始化表达式里读文件：类初始化阶段抛异常
会变成 `NoClassDefFoundError`，比返回 `dev` 难排查得多。必须是 try/catch 后 fallback。

### 2.5 新增模块的登记清单

`CAMLLanguage` 有"新增语言四处登记"的约定，新增**模块**同样有固定清单，漏一处就会出现
"编译通过、打包异常"：

| # | 位置 | 漏掉的后果 |
|---|---|---|
| 1 | `settings.gradle.kts` 的 `include(...)` | 模块不参与构建 |
| 2 | `CAMLVersion/build.gradle.kts` | — |
| 3 | `CAMLBackend/build.gradle.kts` 的 `api(project(":CAMLVersion"))` | 后端无法使用 |
| 4 | `ArchitectureBoundaryTest` 新增 leaf 规则 | **边界黑洞**：新模块可悄悄依赖 backend 而无人发现 |
| 5 | `README.md` 模块列表与结构树 | 文档失真 |
| 6 | `architecture.md` 第 2、3 节 | 文档失真 |
| 7 | `smokeTestPackagedApp` 断言 app-image 内版本等于 `-PcamlVersion` | 可能发出"应用自称 dev"的包 |

`packaging.gradle.kts` **不需要改**：`stageLinuxInput` / Windows 同名任务都是
`from(CAMLFront/install/lib) include("*.jar")`，只要 `CAMLFront` 传递依赖到新模块，jar 会自动
进 app-image；`packagedRuntimeModules` 是 jlink 的 **JDK** 模块列表，与 app 模块无关。

ArchUnit 第 6 条规则（与现有 5 条并列）：

```java
noClasses().that().resideInAPackage("org.chs.camlauncher.version..")
    .should().dependOnClassesThat().resideInAnyPackage(
        "javafx..", "org.chs.camlauncher.backend..", "org.chs.camlauncher.front..",
        "org.chs.camlauncher.ui..", "org.chs.camlauncher.language..")
```

### 2.6 明确不做

| 不做 | 理由 |
|---|---|
| Gradle 构建期弹窗或 `readLine()` 询问版本号 | `System.console()` 在 CI 无 TTY；`JOptionPane` 在 Linux runner 上 `HeadlessException` 或**卡住直到 45/60 分钟超时**；"构建结果取决于是否有人点确认"破坏可复现性 |
| 应用内可编辑版本号 | 版本号是**产物属性**，让用户能改会让 L1 与日志失去基准 |
| Gradle 读取 Git tag | 浅克隆与 Docker 拿不到 tag；构建结果不应依赖本地 git 状态。tag 解析放在 CI |
| `git describe` 自动推版本 | 浅克隆/Docker 拿不到 tag；输出 `v1.2.3-4-gabcdef` 不符合数字点规则；不可复现 |
| 在 L0 引入版本比较器 | 没有调用方；正确性只对"与远端 tag 比对"有意义，属 L1 |

"让用户看到需要填版本号"这件事改为**清晰失败**：Gradle 报错信息直接给出可复制的命令与
tag 对应关系（`tag v1.2.3 → -PcamlVersion=1.2.3`），比弹窗更可检索、不阻塞。
CI 侧的"输入框"是 `workflow_dispatch` 的 `inputs.version`。

### 2.7 验收标准

| 场景 | 期望 |
|---|---|
| `:CAMLFront:run`（无 `-P`） | 关于页与底栏显示 `dev` |
| 打包不带 `-PcamlVersion` | 构建**失败**并提示版本号规则与示例命令 |
| 打包 `-PcamlVersion=1.2.3` | app-image 内 `caml.version=1.2.3`；关于页、底栏、`${launcher_version}`、9 处 `User-Agent` 全部为 `1.2.3` |
| 本地 HEAD 有 tag `v1.2.3`、打包传 `-PcamlVersion=1.1.0` | 构建成功（Gradle 不读 tag）；只有 CI 的 tag 路径不接受这个组合 |
| CI 在 tag `v1.2.3` 上发布 | 包内版本必定是 `1.2.3`（workflow 从 `GITHUB_REF_NAME` 解析，忽略 dispatch 输入） |
| `-Dcaml.version=9.9.9` | 覆盖生效，且 `latest.log` 记录来源为 `system-property` |
| `-Dcaml.version=9.9.9` 时点“检查更新” | 返回 `SKIPPED`：不发起请求、不写缓存、不提示更新也不报失败 |
| `caml-version.properties` 缺失或损坏 | 回退 `dev`，不抛异常、不影响启动 |
| 单测 | 覆盖：正常值、`v1.2.3` 前缀、空白值、缺键、无文件、`-D` 覆盖、非法值回退 |

## 3. 分级方案

L0 的详细规范见 §2；L0.5 的细节见 §3.1。

| 级别 | 内容 | 依赖 | 主要风险 |
|---|---|---|---|
| **L0 版本号可信** | 新建 `CAMLVersion` 模块；`caml-version.properties` 注入版本；四处出口同源；`-Dcaml.version` 覆盖；打包默认值改 `dev`；tag 解析只在 CI | 无 | 低；纯增量、前端零改动、可单独发布与回滚 |
| **L0.5 发布链路加固（已实施）** | `workflow_dispatch` 输入必填且去默认值；release 已存在即失败、去掉默认 `--clobber`；版本单调性检查；`--latest=false` 规则；tag 指向校验；tag 路径补跑测试 | L0（共用版本解析） | 中；会改变现有发布习惯为"失败而非覆盖" |
| **L1 检查与提示（部分实施）** | 已实现 AUTO/MANUAL、启动/手动查询 GitHub `releases/latest`、版本比较、24 小时成功缓存、失败右侧状态和新版本遮罩；未实现顶栏徽标、asset 选择和 `html_url` 展示 | L0 | GitHub 未认证限流 60 次/小时/IP；必须缓存并静默失败 |
| **L2 下载校验与引导** | 复用 `FileDownloader` 下载 asset、`SHA256SUMS-<platform>.txt` 和 Linux `.asc` 签名，校验后落到 `~/.caml/update/<version>/`；默认**引导**而非静默替换：Linux 打开目录并展示安装命令，Windows 启动安装包或提示解压 portable zip | L1 | 客户端必须内置并信任发布公钥；密钥管理成为新的信任根 |
| **L3 签名后自更新** | Windows 由外部 helper 在进程退出后替换 `app/` 与 `runtime/`；Linux 需 root 或改用用户级安装；配合代码签名 | L2 + 代码签名 | 高；签名落地前不应实现 |

### 3.1 L0.5 发布链路加固（已实施）

发布职责已经收敛到 `build.yml` 的单一 `release` job，两个 `Package` workflow 只负责构建并上传平台 artifact。

1. **测试门禁**：`v*` tag 触发 `Build`，Linux/Windows 全量测试通过后才进入两个 package job；
   `Build` 的 tag 运行不使用 `cancel-in-progress`，避免发布被后续运行取消。
2. **手动输入**：两个 `Package` workflow 的 `workflow_dispatch.version` 必填且无默认值；
   `resolve package identity` 不再把空值兜底为 `1.0.0`。tag 路径始终从 `GITHUB_REF_NAME` 取版本。
3. **幂等发布**：release 已存在时默认失败；只有从 tag 手动运行 `Build` 并显式设置
   `force_release=true` 才允许上传并覆盖资产。普通上传不传 `--clobber`。
4. **版本单调性**：release job 读取全部 `v*` tag，用 `sort -V` 求已存在最高版本，
   要求当前版本严格大于它；符合条件后才允许发布。
5. **tag 指向校验**：`git rev-parse refs/tags/<tag>^{commit}` 必须等于**检出后的 `HEAD`**。
   不比较 `GITHUB_SHA`：注解标签（`git tag -a`）的 push 事件里该值可能指向 tag 对象而非提交，
   直接比较会把合法的注解标签判为不一致。tag 类型与两个 SHA 一并写进 Run Summary 便于排查。
6. **`latest` 控制**：创建 release 时显式 `--latest=false`；资产上传和校验和回读成功后才执行
   `gh release edit <tag> --latest`。单调性检查保证当前版本就是最高版本。
7. **发布后自校验**：`smokeTestPackagedApp` 继续断言 app-image 内版本；release job 上传后重新下载
   `SHA256SUMS-linux.txt` / `SHA256SUMS-windows.txt`，与本地产物逐字节比较。
   另外校验每个包文件名都含本次 tag 版本号，挡住"tag 是 1.0.2、产物还是 1.0.1"的错配。

## 4. 约束与设计要点

- **不走下载源镜像。** `SourceAwareHttpClient` 会按 `DownloadSource` 改写 URL（BMCLAPI 等只镜像
  Mojang，不镜像 GitHub）。更新检查应像 `ModApiHttpClient` 一样直连 GitHub，或把"非镜像 JSON
  GET"下沉为独立组件后再复用。
- **缓存与限流。** 结果写 `~/.caml/cache/update.json`，24 小时内不重复请求；403/限流按"暂时
  无法检查"处理，不报错、不阻塞启动、不进 UI 日志的错误级别。
- **启动路径零影响。** 检查必须走既有的 `caml-check-worker`（`ControllerContext` 已提供），
  失败静默；启动游戏流程不得等待更新检查。
- **安装形态识别。** 需要区分 deb / rpm / Windows EXE 安装式 / Windows portable zip / 源码运行：
  portable 无法自更新，只能提示下载新 zip；**L2/L3 的自动替换对源码运行（`dev`）直接跳过**。
  注意这与更新检查是两件事：`dev` 仍会检查并提示更新（因为它一定早于任何正式发布），
  只有 `-Dcaml.version` 诊断覆盖才跳过检查（见 §2.2 R5）。
- **asset 命名契约。** 现有产物名固定，deb/rpm 用下划线分隔版本，Windows 用前后缀：
  `caml-launcher_<version>-<release>_amd64.deb`、`caml-launcher-<version>-<release>.x86_64.rpm`、
  `caml-launcher-<version>-<release>-windows-x64.exe`、`...-portable.zip`。
  校验和文件名在上传时被改写为 `SHA256SUMS-linux.txt` / `SHA256SUMS-windows.txt`。
  客户端按这组名字匹配，改名即破坏更新链路（`Validate release` 会拒绝不含版本号的包名）。
- **预发布过滤。** `releases/latest` 不返回 prerelease/draft，但若将来改用 `releases` 列表，
  必须显式过滤 `prerelease` 与 `draft`。
- **构建期零交互。** 任何需要人工确认的构建步骤都不进入 Gradle：CI 用 `workflow_dispatch`
  输入，本地用清晰失败 + 可复制命令（见 §2.6）。
- **Gradle 不读 Git。** 构建结果只由 `-PcamlVersion` 决定；"tag → 版本"的解析是 CI 的职责，
  本地浅克隆、Docker、Windows 都不影响产物。
- **版本比较规则先定，代码后写。** L0 不实现比较器，但规则现在固定：按点分段、逐段数值比较、
  长度不足补 0；`dev`、含非数字段、或 `-Dcaml.version` 诊断值一律视为不可比较。L1 的 `Version`
  只是把这段规则翻译成代码。

## 5. 接口形态与缺口

当前已实现的最小接口：

```text
backend/update/
  UpdateService        GitHub latest release 查询、24h 缓存、版本比较、诊断覆盖时跳过
  UpdateCheckResult    UP_TO_DATE / UPDATE_AVAILABLE / SKIPPED、当前版本、最新版本
api/BackendUpdate      checkForUpdate()
settings               updateCheckMode（AUTO / MANUAL）
cache                  ~/.caml/cache/update.json
CAMLVersion/Version    数字点版本的解析与数值比较（update 与 VersionInfo 共用）
```

`SKIPPED` 的语义是“本次没比”：`latestVersion` 与 `currentVersion` 相同，前端与它按
`UP_TO_DATE` 一样静默处理，**不得**据此弹更新提示。

仍待实现：顶栏更新徽标、asset 选择、发布说明展示、更新包下载与 `SHA256SUMS-*` 校验、
引导安装。设置页已有“启动器”页面、“检查更新模式”和“更新”分组；失败结果显示在按钮右侧，
发现新版本时显示“关闭 / 更新”遮罩卡片，“更新”按钮暂未接下载。

## 6. 测试要点

- **L0**：`VersionInfo` 的取值优先级与回退（正常值、`v1.2.3` 前缀、空白、缺键、无文件、`-D` 覆盖、
  非法值回退）；`User-Agent` 拼接；9 处 `User-Agent` 与四处出口同源（`:CAMLFront:run` 下显示 `dev`）。
- **L0**：ArchUnit 第 6 条 leaf 规则；`smokeTestPackagedApp` 的版本一致性断言。
- **L0.5**：`build.yml` 与两个 Package workflow 已通过 `actionlint`；版本单调比较用临时 Git 仓库验证了
  `1.10.0 > 1.9.0`、旧版本拒绝和新版本接受。实际 GitHub Release 验收需在 tag 运行中确认：
  空手动版本失败、tag 忽略 dispatch 输入、重复 release 默认失败、非最高版本被拒绝、
  tag 指向不一致失败，以及上传后校验和回读一致。
- **L1 已实现**：`UpdateServiceTest` 覆盖 `1.10.0 > 1.9.0`、`dev` 视为可更新、24 小时缓存命中、
  25 小时后刷新、404 无 release、坏 JSON 和缓存不写入失败结果；`-Dcaml.version` 覆盖时返回
  `SKIPPED` 且不发起请求、不写缓存；最新版本不可比较时抛 `IllegalArgumentException`。
- **L1 版本类型**：`VersionTest` 覆盖去前导 `v`、拒绝 `dev`/后缀/空段、逐段数值比较、
  缺失段补 0、超长数字段、`equals`/`hashCode` 与比较一致。
- **L1 前端已实现**：`LauncherUpdateSettingsViewTest` 覆盖 AUTO 启动检查一次、MANUAL 不启动检查、
  失败右侧状态、新版本遮罩、已是最新无右侧文案和官网按钮。
- **L1 未实现**：asset 选择、顶栏更新徽标、手动强制刷新和发布说明展示。
