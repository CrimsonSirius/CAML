# CAML 启动器版本与更新

> 本文于 2026-12-03 自 `architecture.md` 第 11 节移出。**L0 已实施**，L0.5 与 L1–L3 仍是方案。
> 最后核对时间：2026-12-03；基线提交：`05efb1a`。
> 未实现状态汇总见 [roadmap.md](roadmap.md)。

**状态**：§2（L0）已落地，见下方「实施记录」；§3 起的 L0.5 / L1–L3 仍是方案，不在其它文档另立规则。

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
| `caml-version.properties` 缺失或损坏 | 回退 `dev`，不抛异常、不影响启动 |
| 单测 | 覆盖：正常值、`v1.2.3` 前缀、空白值、缺键、无文件、`-D` 覆盖、非法值回退 |

## 3. 分级方案

L0 的详细规范见 §2；L0.5 的细节见 §3.1。

| 级别 | 内容 | 依赖 | 主要风险 |
|---|---|---|---|
| **L0 版本号可信** | 新建 `CAMLVersion` 模块；`caml-version.properties` 注入版本；四处出口同源；`-Dcaml.version` 覆盖；打包默认值改 `dev`；tag 解析只在 CI | 无 | 低；纯增量、前端零改动、可单独发布与回滚 |
| **L0.5 发布链路加固** | `workflow_dispatch` 输入必填且去默认值；release 已存在即失败、去掉 `--clobber`；版本单调性检查；`--latest=false` 规则；tag 指向校验；tag 路径补跑测试 | L0（共用版本解析） | 中；会改变现有发布习惯为"失败而非覆盖" |
| **L1 检查与提示** | 后端 `update/` 包查询 `GET /repos/{owner}/{repo}/releases/latest`；解析 `tag_name` / `body` / `html_url` / `assets[]`；按平台与安装形态选 asset；关于页"检查更新"按钮 + 启动后静默检查一次；有新版时给非阻塞徽标；`updateCheckMode` 设置；`Version` 类型与数值比较 | L0 | GitHub 未认证限流 60 次/小时/IP；必须缓存并静默失败 |
| **L2 下载校验与引导** | 复用 `FileDownloader` 下载 asset 与 `SHA256SUMS-<platform>.txt`，校验后落到 `~/.caml/update/<version>/`；默认**引导**而非静默替换：Linux 打开目录并展示安装命令，Windows 启动安装包或提示解压 portable zip | L1 | 校验和与产物同源，只能防传输损坏，不能防仓库被攻破 |
| **L3 签名后自更新** | Windows 由外部 helper 在进程退出后替换 `app/` 与 `runtime/`；Linux 需 root 或改用用户级安装；配合代码签名 | L2 + 代码签名 | 高；签名落地前不应实现 |

### 3.1 L0.5 发布链路加固

核查发现的四个现状漏洞：

| # | 位置 | 问题 | 后果 |
|---|---|---|---|
| V1 | `package-linux.yml` / `package-windows.yml` 的 release job | `gh release view \|\| gh release create \|\| gh release view` 后 `upload --clobber` | 同 tag 重跑会**静默覆盖**已发布产物，用户手上的包与线上 SHA256 不一致 |
| V2 | 两个 `package-*.yml` 的 `concurrency` | `cancel-in-progress: false` | 同 tag 连推两次会**排队**而非取消，两次都发布，后到的胜出 |
| V3 | `build.yml` 的 `on.push` | 只列 `branches: '**'`，**不含 tag** | tag 推送时不跑 `build` → 发布路径**不经过测试**；`package-*.yml` 自身也没有测试步骤 |
| V4 | `gh release create` 默认行为 | `--latest` 默认为 true | `releases/latest` 按 **created_at** 取"最新"而非 semver 最高；重发或重建旧版本会把 latest 指回旧版，L1 客户端永远收不到新版 |

四层校验：

1. **构建期**（Gradle）：格式校验（已有）+ 显式 `-PcamlVersion`（R3）；不读 tag（R4 移到 CI）。
2. **CI 发布期**（真正的闸门）：
   - **幂等检查**：`gh release view <tag>` 成功即**失败**；不吞错、不加 `--clobber`；需要重发时用显式 `--force` 输入（默认 false）；
   - **单调性检查**：取已发布 tag，`sort -V` 取最大值，要求新版本严格大于它（同时治 V1/V4）；
   - **tag 指向校验**：`git rev-parse <tag>^{commit}` 必须等于 `GITHUB_SHA`，防 tag 被 `-f` 移动后仍发布；
   - **tag 输入唯一**：tag 路径忽略 `workflow_dispatch` 的 `inputs.version`，版本只来自 `GITHUB_REF_NAME`；
   - **`--latest=false`**：除当前最高版本外，一律不碰 latest 指针。
3. **发布后自校验**：`smokeTestPackagedApp` 断言 app-image 内版本等于 `-PcamlVersion`；上传后回读 `SHA256SUMS-*.txt` 与本地产物比对。
4. **平台侧**：GitHub Repository ruleset 对 `v*` tag 禁止删除与 force-update，把"不移动 tag"从约定变成强制。

V3 的修法：把 `v*` 加入 `build.yml` 的 `on.push.tags`，让 `windows-packages` 的
`needs: build` 在 tag 路径上真正生效；或在 `package-*.yml` 的 `package` job 里补一步 `./gradlew test`。
`package.md` 声称"Windows 打包要求 Windows 用例先通过"，目前在 tag 路径上并不成立。

`workflow_dispatch` 的输入同时收紧：`required: true`、删除 `default: 1.0.0`、删除 `resolve package identity` 里
`if [ -z "$version" ]; then version="1.0.0"; fi` 的兜底（空值直接 `::error::` 退出）。
这就是"提示框/文本框"的最终落点：**只在 CI 提供输入框，构建期不做任何交互**。

## 4. 约束与设计要点

- **不走下载源镜像。** `SourceAwareHttpClient` 会按 `DownloadSource` 改写 URL（BMCLAPI 等只镜像
  Mojang，不镜像 GitHub）。更新检查应像 `ModApiHttpClient` 一样直连 GitHub，或把"非镜像 JSON
  GET"下沉为独立组件后再复用。
- **缓存与限流。** 结果写 `~/.caml/cache/update.json`，24 小时内不重复请求；403/限流按"暂时
  无法检查"处理，不报错、不阻塞启动、不进 UI 日志的错误级别。
- **启动路径零影响。** 检查必须走既有的 `caml-check-worker`（`ControllerContext` 已提供），
  失败静默；启动游戏流程不得等待更新检查。
- **安装形态识别。** 需要区分 deb / rpm / Windows EXE 安装式 / Windows portable zip / 源码运行：
  portable 无法自更新，只能提示下载新 zip；源码运行（`dev`）直接跳过。
- **asset 命名契约。** 现有产物名固定为 `caml-launcher-<version>-<release>-<platform>.{deb,rpm,exe}`、
  `...-portable.zip`，校验和文件名在上传时被改写为 `SHA256SUMS-linux.txt` /
  `SHA256SUMS-windows.txt`。客户端按这组名字匹配，改名即破坏更新链路。
- **预发布过滤。** `releases/latest` 不返回 prerelease/draft，但若将来改用 `releases` 列表，
  必须显式过滤 `prerelease` 与 `draft`。
- **构建期零交互。** 任何需要人工确认的构建步骤都不进入 Gradle：CI 用 `workflow_dispatch`
  输入，本地用清晰失败 + 可复制命令（见 §2.6）。
- **Gradle 不读 Git。** 构建结果只由 `-PcamlVersion` 决定；"tag → 版本"的解析是 CI 的职责，
  本地浅克隆、Docker、Windows 都不影响产物。
- **版本比较规则先定，代码后写。** L0 不实现比较器，但规则现在固定：按点分段、逐段数值比较、
  长度不足补 0；`dev`、含非数字段、或 `-Dcaml.version` 诊断值一律视为不可比较。L1 的 `Version`
  只是把这段规则翻译成代码。

## 5. 规划中的接口形态

仅作为实现参考，当前代码中不存在：

```text
CAMLVersion/
  VersionInfo          version() / userAgent() / source()
  BuildProperties      读 caml-version.properties，失败返回 fallback
backend/update/        （L1）
  UpdateService        查询、缓存、比较、平台 asset 选择
  UpdateInfo           最新版本、当前版本、是否可更新、产物列表、发布时间、说明、发布页
  UpdateAsset          name、url、size、sha256、platform、安装形态
api/BackendUpdate      （L1）facade：checkForUpdate() / downloadUpdate(asset, listener) / launchInstaller()
settings               （L1）updateCheckMode（AUTO / MANUAL / OFF）与 lastUpdateCheckEpoch
cache                  （L1）~/.caml/cache/update.json
```

前端侧：`AboutSettingsView` 增加"检查更新"与结果行；`MainView` 顶栏在有新版时显示非阻塞徽标，
点击进入关于页。不新增独立页面。

## 6. 测试要点

- **L0**：`VersionInfo` 的取值优先级与回退（正常值、`v1.2.3` 前缀、空白、缺键、无文件、`-D` 覆盖、
  非法值回退）；`User-Agent` 拼接；9 处 `User-Agent` 与四处出口同源（`:CAMLFront:run` 下显示 `dev`）。
- **L0**：ArchUnit 第 6 条 leaf 规则；`smokeTestPackagedApp` 的版本一致性断言。
- **L0.5**：`workflow_dispatch` 空版本号必须失败；tag 路径忽略 dispatch 输入；重复 tag 发布必须失败；
  非最高版本不得改写 latest 指针；tag 指向与 `GITHUB_SHA` 不一致必须失败。
- **L1**：版本解析与比较（`v1.0.0` / `1.0.0` / `1.0.0-1` / `dev` / 非数字段；`1.10.0 > 1.9.0`）。
- **L1**：asset 选择（Linux deb 安装版、Linux rpm、Windows EXE、Windows portable、无法识别的形态）。
- **L1**：网络异常（本地 `HttpServer` 模拟 200 / 404 无 release / 403 限流 / 超时 / 坏 JSON），
  断言全部落入"暂时无法检查"且不抛到 UI。
- **L1**：缓存（24 小时内第二次调用不发起请求；手动检查强制刷新）；未发布构建跳过检查。
