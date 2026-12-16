# CAML

CAML 是 Java 25 + JavaFX 的 Minecraft 启动器，采用五模块结构：纯 Java 后端、独立版本模块、
语言生成模块、JavaFX 控件库和 JavaFX 应用层。

许可证：[GPL-3.0-only](LICENSE)。

> 文档基线：2026-12-16。全局基线只在此处维护；各文档只记录最后核对时间。当前事实以代码、测试和 `design/architecture.md` 为准；
> 尚未实现的能力统一维护在 [design/roadmap.md](design/roadmap.md)。

## 模块

| 模块 | 职责 |
|---|---|
| `CAMLBackend` | 元数据、下载、安装、账号、语言运行时、Java、实例、内容、启动、退出与更新检查入口；纯 Java，不依赖 JavaFX |
| `CAMLVersion` | 版本号、更新检查、数字点版本比较和 Linux/Windows 打包编排；Java 代码不依赖应用模块，更新服务使用 Gson 与 Log4j API |
| `CAMLUI` | JavaFX 控件、布局、页面宿主和结构 CSS；不依赖后端 |
| `CAMLLanguage` | 语言生成器；生成的 11 套 JSON 写入 `CAMLBackend` 资源，不进入运行时依赖 |
| `CAMLFront` | JavaFX 页面、控制器、状态绑定和异步任务；不直接读写文件、发 HTTP 或启动进程 |

依赖方向：`CAMLFront → CAMLBackend → CAMLVersion`，`CAMLFront → CAMLUI`；`CAMLLanguage` 仅作为构建期生成器。

## 已实现能力

- 原版、Fabric、Quilt、Forge、NeoForge、OptiFine（仅 Forge）安装。
- 官方版本清单与单版本 JSON、`inheritsFrom`、`arguments`、`rules`、`libraries`、`assetIndex`、
  `javaVersion`、`downloads` 和 Log4j 配置。
- 官方 / BMCLAPI 镜像 / 自定义下载源：默认官方优先并回退镜像，只有用户显式选择镜像模式时
  才镜像优先并回退官方；SHA-1 校验、临时文件、`.part` 续传、Range 分片、取消、并发限制；
  `ATOMIC_MOVE` 不支持时降级为普通移动。
- 新实例 staging 后发布；实例锁、共享库写事务与读租约、Mod 更新备份与回滚。
- Forge/NeoForge 缺 `.sha1`、OptiFine installer 无哈希时，写盘前弹出高斯模糊停止/继续确认；
  停止不留下版本、staging 或安装器文件。
- FULL / NONE 版本隔离；整合包实例在启动和实例内容入口强制 FULL。
- Mod、光影、资源包、地图和 Modrinth `.mrpack` / CurseForge `manifest.json` 整合包。
- 离线、Microsoft 设备码、Yggdrasil、authlib-injector、多角色和实例账号。
- Java 扫描、手动添加、禁用、托管下载、版本建议和最接近运行时选择。
- 启动计划、classpath、JVM / 游戏参数、占位符替换、natives、virtual assets、进程日志、
  合并 stdout/stderr 后的整段输出分析、退出分类和崩溃规则。
- 多实例启动会话：不同实例可并行启动/运行，同一实例由前端拒绝重复启动；`sessionId` 贯穿
  进程回调、退出、崩溃和语言重建后的状态恢复。
- 崩溃卡片由壳层 `MainView` 显示，离开主页及语言重建后仍可见；提供打开游戏日志、
  崩溃报告目录和启动器日志。分析会扫描实际游戏目录的 `latest.log`、`debug.log`、
  `crash-reports` 和 `hs_err_pid*.log`，并映射常见 Windows/Unix 原生崩溃信号。
- 前端崩溃兜底：未捕获异常弹出去重、限流的独立窗口，可复制详情后关闭继续使用；
  `init()`/`start()` 的启动失败也会显示窗口并等待关闭，不会静默闪退。
- 自定义窗口、外部 CSS 主题（内置 `coffee` / `night`，默认 `night`）、11 种语言和任务中心。
- 启动器版本与更新：版本号由 `-PcamlVersion` 注入，关于页、底栏、游戏参数 `${launcher_version}`
  与 HTTP `User-Agent` 同源；AUTO/MANUAL 更新检查查询 GitHub latest，成功结果缓存 24 小时，
  启动时自动检查、设置页可手动检查，有新版弹提示遮罩（遮罩内“更新”按钮尚未绑定动作）。
- Linux deb/rpm、AUR 用 app-image tar.gz、Windows EXE/portable ZIP 打包；Linux 发布包含
  SHA-256 与 GPG detached 签名。AUR `caml-launcher-bin` 包文件已准备，受 AUR 注册关闭影响
  尚未发布。

## 构建与运行

需要 JDK 25。仓库自带 Gradle Wrapper。

```bash
./gradlew test
./gradlew :CAMLFront:run
```

Windows：

```powershell
.\gradlew.bat test
.\gradlew.bat :CAMLFront:run
```

`CAMLFront` 的 run/installDist/jpackage 必须保留：

```text
-Djavafx.enablePreview=true
-Djavafx.suppressPreviewWarning=true
```

## 常用任务

```bash
./gradlew :CAMLBackend:test
./gradlew :CAMLFront:test
./gradlew :CAMLLanguage:test
./gradlew :CAMLVersion:test
./gradlew :CAMLLanguage:generateTranslation
./gradlew :CAMLVersion:generateVersionProperties
```

真实客户端冒烟是手动工作流，需要 `CAML_REAL_CLIENT_SMOKE=true`、Xvfb 和真实客户端资源：

```bash
./gradlew :CAMLBackend:realClientSmoke
```

## 打包

打包使用 Zulu 25 和 jpackage。版本号只认 `-PcamlVersion`，未传入时打包失败；Gradle 不读取 Git tag。

```bash
./gradlew packageLinux "-PcamlJdkHome=/path/to/zulu-25" "-PcamlVersion=1.2.3"
.\gradlew.bat packageWindows "-PcamlJdkHome=C:\path\to\zulu-25" "-PcamlVersion=1.2.3"
```

产物位于 `build/packages/linux/` 与 `build/packages/windows/`，并带 `SHA256SUMS.txt`。
Linux 还会生成 `caml-launcher-<版本>-linux-x64.tar.gz`，供 AUR `caml-launcher-bin` 使用。
打包任务由 `CAMLVersion/build-logic` 的 convention plugin 提供，打包上下文（版本、目录、JDK、
运行时模块、被分发项目）由 `camlPackaging` 扩展统一提供，根项目保留同名别名；
已在本机验证 `packageWindowsPortable` + `smokeTestPackagedApp`，Linux 验证
`packageLinux --configuration-cache`。

Linux deb/rpm 通过 GitHub Releases 分发，没有 apt/rpm 软件源；启动器只检查新版本，
用户仍需手动下载并安装新包。AUR `caml-launcher-bin` 的 PKGBUILD 和 CI `makepkg` 校验已准备，
但 AUR 新账号注册仍关闭，尚未实际上传。详细任务图、许可证、签名和冒烟检查见
[design/package.md](design/package.md)。
AUR 发布步骤见 [packaging/aur/README.md](packaging/aur/README.md)。

## 运行时目录

默认数据目录 `~/.caml`，默认游戏目录 `~/.minecraft`。

```text
~/.caml/settings.properties
~/.caml/theme.txt
~/.caml/themes/*.css
~/.caml/lang/*.json
~/.caml/logs/latest.log
~/.caml/cache/version_manifest_v2.json
~/.caml/cache/update.json
~/.caml/cache/mod-icons/
~/.caml/java/<platform>/<name>/
~/.caml/accounts/accounts.json
~/.caml/accounts/secret.key
~/.caml/accounts/servers.json
~/.caml/authlib-injector/1.2.5/
~/.minecraft/versions/<id>/
~/.minecraft/versions/.caml-version-install-*/
~/.minecraft/versions/.caml-modpack-stage-*/
~/.minecraft/versions/.caml-locks/
~/.minecraft/libraries/
~/.minecraft/assets/
~/.minecraft/mods|resourcepacks|shaderpacks|saves/
```

`libraries` 和 `assets` 始终位于游戏根目录；FULL 只改变 `--gameDir`，NONE 使用根目录。

## 安全与边界

- Microsoft 登录只使用官方 OAuth 设备码，不收集密码。
- refresh token 加密保存；access token 不写入日志。`AuthSession`、`YggdrasilSession`、
  `LaunchPlan`、`LaunchCommand` 和 `GameLaunch` 已做脱敏输出；账号 facade 只返回不含 token 的
  `AccountSummary`，前端公开启动结果不包含认证会话或完整启动计划。
- 启动命令使用 `List<String>` 构建，不拼接 shell 字符串；未知占位符会在启动前失败。
- Forge/NeoForge/OptiFine installer 是外部 Java 子进程；其内部网络不继承 CAML 的镜像、代理、
  重试和超时设置。
- 发布包不包含 Minecraft 客户端 jar、assets、libraries、游戏资源或 `CAMLLanguage` 生成器。

## 文档

- [design/README.md](design/README.md)：设计文档导航
- [design/architecture.md](design/architecture.md)：模块、生命周期、facade、数据目录、线程与安全边界
- [design/version-download-and-launch.md](design/version-download-and-launch.md)：版本、下载、安装、classpath 与进程
- [design/auth.md](design/auth.md)：离线、Microsoft、Yggdrasil 与凭据存储
- [design/runtime.md](design/runtime.md)：游戏 Java 检测、建议与托管下载
- [design/ui.md](design/ui.md)：页面结构、主题令牌、焦点与无障碍
- [design/package.md](design/package.md)：jpackage、Linux/Windows 产物、CI 与签名
- [design/version.md](design/version.md)：启动器版本号与更新检查
- [design/Implement.md](design/Implement.md)：当前实现能力矩阵
- [design/change-log.md](design/change-log.md)：按轮次记录已落地改动
- [design/roadmap.md](design/roadmap.md)：唯一的未来能力清单
- [CONTRIBUTING.md](CONTRIBUTING.md)：协作、提交信息、PR 与文档规则
