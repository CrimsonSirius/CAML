# CAML 启动器版本与更新

> 本文于 2026-12-03 自 `architecture.md` 第 11 节移出，正文沿用原描述，**尚未实施**。
> 最后核对时间：2026-12-03；基线提交：`3a1b952`。
> 未实现状态汇总见 [roadmap.md](roadmap.md)。

**状态**：这是一份方案，不是当前实现。方案未最终确认，实施前不在其它文档另立规则。

已确认的方向只有一条：**打包版本不从 Git tag 推断**；未显式传入 `-PcamlVersion=<版本>` 时，
版本按 `dev` 处理。其余细则（包括 §2.1 中把 HEAD 的 `v*` tag 列为构建期来源）仍在讨论，
落地时以本文修订为准。

## 1. 现状核查

| 事实 | 位置 | 后果 |
|---|---|---|
| 应用内版本号硬编码 `1.0-SNAPSHOT` | `CAMLBackend.VERSION`、`LaunchPlaceholders.LAUNCHER_VERSION` | 关于页与游戏内 `launcher_version` 都不是真实版本 |
| 打包版本号只进包元数据 | `gradle/packaging.gradle.kts` 的 `camlVersion` → jpackage `--app-version`、deb/rpm `Version` | 应用无法知道自己是哪个发布版 |
| `caml.properties` 不含版本号 | `CAMLBackend` 的 `generateBuildProperties` 只写 CurseForge Key 与 Microsoft Client ID | 没有"应用版本"的注入通道 |
| 无任何更新检查 | 全仓库只有 `AuthlibInjectorService` 的 authlib-injector releases 链接 | 用户既得不到通知也无升级入口 |
| 发布侧已可用 | `Package Linux` / `Package Windows` 在 `v*` tag 上 `gh release create` + 上传产物与 `SHA256SUMS-<platform>.txt` | 新版信息已公开，客户端不读取 |
| 无 apt/dnf 仓库 | README 让用户 `apt install ./xxx.deb` | 包管理器也无法升级 |
| 无代码签名 | 见 `package.md`「发布包不做代码签名」 | 静默自更新会引入供应链风险 |

release notes 目前由 `gh release create --notes "CAML $GITHUB_REF_NAME"` 生成，
内容只有标题，**没有变更说明**；若要在更新提示里展示"更新了什么"，必须先改发布流程，
把 `change-log.md` 的对应轮次提炼进 release notes（或改用 release 正文维护）。

## 2. L0：版本号规范（已定稿，未实施）

### 2.1 来源与优先级

**构建期**（决定打进包里的是什么）：

1. `-PcamlVersion=X` —— CI 与本地发布都走这里，必须匹配 `[0-9]+(\.[0-9]+)*`；
2. HEAD 上的 `v*` tag（本地没有 tag 时跳过这一步）；
3. `dev` —— 以上都没有时的归属，**不打 tag 就默认不是发布包**。

> 第 2 条与"打包不从 tag 推断"的确认方向不一致，待最终确定。

**运行期**（决定界面与游戏看到什么）：

1. `-Dcaml.version=X` —— 只用于诊断与排查；
2. 模块内 `caml-version.properties` 的 `caml.version`；
3. `dev`。

运行期实际来源（`system-property` / `bundled` / `fallback`）必须在 `latest.log` 记录一次，
否则出现 `dev` 时无法判断是"构建没注入"还是"`-D` 写错了"。

### 2.2 规则清单

| 规则 | 内容 | 落地位置 |
|---|---|---|
| R1 | **git tag 是唯一真相**，`camlVersion` = tag 去前导 `v` | CI + Gradle |
| R2 | `camlRelease`（`1` / PR 号 / run number）只进包名与包 `Version:` 第二段，**永不参与应用内比较** | CI |
| R3 | 打包必须显式提供版本号；`packaging.gradle.kts` 默认值由 `1.0.0` 改为 `dev`，靠已有 `validatePackageVersion` 拦截 | Gradle |
| R4 | HEAD 有 `v*` tag 且与 `-PcamlVersion` 不一致 → 构建失败；**HEAD 无 tag 视为 `dev`，不报错** | Gradle |
| R5 | `-Dcaml.version` 只影响显示；L1 一旦检测到该属性被设置就跳过更新检查 | L1 |
| R6 | 版本号只含数字与点，**不含** build number / commit sha | 校验正则 |
| R7 | **同一 tag 不重发**，校验细则见 §3.1 L0.5 | CI |
| R8 | 预发布不用版本后缀，改用 GitHub 的 `--prerelease` 标记；版本号永远纯数字 | CI |

R4 的判定语义要写清楚：`git describe --tags --exact-match HEAD` 取不到 tag 时**静默跳过**，
因为本地开发与浅克隆都可能没有 tag；取到了就必须与 `-PcamlVersion` 相等。

### 2.3 四个显示出口必须同源

L0 完成后，以下四处都由同一份取值决定，不得各自硬编码：

| 出口 | 位置 |
|---|---|
| 关于页 | `AboutSettingsView` → `BackendStatus.version()` |
| 底栏 | `MainView` 的 `footer.status` → `BackendStatus.version()` |
| 游戏参数 | `LaunchPlaceholders` 的 `${launcher_version}` |
| HTTP 头 | `SourceAwareHttpClient` / `ModApiHttpClient` 的 `User-Agent: CAML/<version>` |

`BackendStatus.version` 在 L0 保持 `String`（前端只做展示、不解析），L1 才考虑换成 `Version` 类型。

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

三条硬约束：

1. **资源名必须是 `caml-version.properties`，不能复用 `caml.properties`。**
   `CAMLBackend` 的 jar 里已有 `/caml.properties`（CurseForge Key 与 Microsoft Client ID）。
   两个 jar 同时挂在 `--module-path=$APPDIR` 时，同名资源解析到谁取决于类路径顺序。
2. **读取锚点必须在本模块内**（`VersionInfo.class.getResourceAsStream(...)`）。
   命名（自动）模块的 `Class.getResourceAsStream` 只看本模块资源；用 `CAMLBackend` 的类去读
   会稳定返回 `null` 并在安装版里静默回退 `dev`，而 IDE 里一切正常。同一条坑已记录在
   `BundledLanguageResources` 的注释里。同时保留 context classloader 兜底以支持 IDE / 单测。
3. **构建期生成任务住在本模块**，带 `outputs.upToDateWhen { false }`；
   `CAMLBackend` 那份 `generateBuildProperties` 继续只管密钥，两者互不依赖。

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
| `git describe` 自动推版本 | 浅克隆/Docker 拿不到 tag；输出 `v1.2.3-4-gabcdef` 不符合数字点规则；不可复现 |
| 在 L0 引入版本比较器 | 没有调用方；正确性只对"与远端 tag 比对"有意义，属 L1 |

"让用户看到需要填版本号"这件事改为**清晰失败**：Gradle 报错信息直接给出可复制的命令与
tag 对应关系（`tag v1.2.3 → -PcamlVersion=1.2.3`），比弹窗更可检索、不阻塞。
CI 侧的"输入框"是 `workflow_dispatch` 的 `inputs.version`。

### 2.7 验收标准

| 场景 | 期望 |
|---|---|
| `:CAMLFront:run`（无 `-P`、HEAD 无 tag） | 关于页与底栏显示 `dev` |
| 打包不带 `-PcamlVersion` | 构建**失败**并提示版本号规则与示例命令 |
| 打包 `-PcamlVersion=1.2.3` | app-image 内 `caml.version=1.2.3`；关于页、底栏、`${launcher_version}`、`User-Agent` 全部为 `1.2.3` |
| HEAD 有 tag `v1.2.3` 且 `-PcamlVersion=1.1.0` | 构建失败（R4） |
| HEAD 有 tag `v1.2.3` 且不传 `-P` | 取 tag 值 `1.2.3`（构建期优先级第 2 条） |
| `-Dcaml.version=9.9.9` | 覆盖生效，且 `latest.log` 记录来源为 `system-property` |
| `caml-version.properties` 缺失或损坏 | 回退 `dev`，不抛异常、不影响启动 |
| 单测 | 覆盖：正常值、`v1.2.3` 前缀、空白值、缺键、无文件、`-D` 覆盖、非法值回退 |

## 3. 分级方案

L0 的详细规范见 §2；L0.5 的细节见 §3.1。

| 级别 | 内容 | 依赖 | 主要风险 |
|---|---|---|---|
| **L0 版本号可信** | 新建 `CAMLVersion` 模块；`caml-version.properties` 注入版本；四处出口同源；`-Dcaml.version` 覆盖；打包默认值改 `dev` + R4 tag 一致性校验 | 无 | 低；纯增量、前端零改动、可单独发布与回滚 |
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

1. **构建期**（Gradle）：格式校验（已有）+ 显式 `-PcamlVersion`（R3）+ tag 一致性（R4）。
2. **CI 发布期**（真正的闸门）：
   - **幂等检查**：`gh release view <tag>` 成功即**失败**；不吞错、不加 `--clobber`；需要重发时用显式 `--force` 输入（默认 false）；
   - **单调性检查**：取已发布 tag，`sort -V` 取最大值，要求新版本严格大于它（同时治 V1/V4）；
   - **tag 指向校验**：`git rev-parse <tag>^{commit}` 必须等于 `GITHUB_SHA`，防 tag 被 `-f` 移动后仍发布；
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
  非法值回退）；`User-Agent` 拼接；四处出口同源（`:CAMLFront:run` 下显示 `dev`）。
- **L0**：ArchUnit 第 6 条 leaf 规则；`smokeTestPackagedApp` 的版本一致性断言。
- **L0.5**：`workflow_dispatch` 空版本号必须失败；重复 tag 发布必须失败；非最高版本不得改写
  latest 指针；tag 指向与 `GITHUB_SHA` 不一致必须失败。
- **L1**：版本解析与比较（`v1.0.0` / `1.0.0` / `1.0.0-1` / `dev` / 非数字段；`1.10.0 > 1.9.0`）。
- **L1**：asset 选择（Linux deb 安装版、Linux rpm、Windows EXE、Windows portable、无法识别的形态）。
- **L1**：网络异常（本地 `HttpServer` 模拟 200 / 404 无 release / 403 限流 / 超时 / 坏 JSON），
  断言全部落入"暂时无法检查"且不抛到 UI。
- **L1**：缓存（24 小时内第二次调用不发起请求；手动检查强制刷新）；未发布构建跳过检查。
