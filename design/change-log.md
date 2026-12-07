# 变更记录

> 本文件只记录已落地改动。每条固定“日期、基线、改动、验证、当时未实施”。
> 当前能力见 [Implement.md](Implement.md)；未来能力见 [roadmap.md](roadmap.md)。

## 2026-12-07 AUR 预发布适配

基线：`88ed554`。

- 新增 `packageLinuxArchive`，生成 `caml-launcher-<版本>-linux-x64.tar.gz`，保留 app-image
  可执行位，并纳入 `packageLinux` 的 `SHA256SUMS.txt`。
- 新增 `packaging/aur/PKGBUILD.in`、`caml-launcher-bin.install`、`update-aur.sh` 和 AUR
  发布说明；PKGBUILD 与安装脚本使用 0BSD。
- `Build` workflow 新增 `aur-package` job，在 Arch 容器中执行 `makepkg` 并上传
  `caml-aur-package` artifact；`release` 依赖该 job，但不自动推送 AUR。
- 更新 README、architecture、package、version、Implement、runtime、roadmap、TODO、DANGER、
  HANDOFF 和文档索引。

验证：`./gradlew test` 通过；`./gradlew packageLinux --configuration-cache -PcamlVersion=1.2.3`
通过；`sha256sum -c` 通过；本机 `makepkg --nodeps --noconfirm --cleanbuild` 生成
`caml-launcher-bin-1.2.3-1-x86_64.pkg.tar.zst`。

当时未实施：AUR 实际上传（注册自 2026-06-15 起多次关闭，2026-07-13 短暂恢复后再次关闭；
截至 2026-12-03 仍无手动开户流程和恢复时间表）；Arch 官方仓库源码包仍需 Package Maintainer
赞助。

## 2026-12-07 更新与打包迁入 CAMLVersion / build-logic

基线：`8ce78e1`。

- 将 `UpdateService`、`UpdateCheckResult` 和更新错误迁入 `CAMLVersion.version.update`；
  `BackendUpdate` 只负责转换为后端稳定错误码。
- 将打包实现迁入 `CAMLVersion/build-logic`，提供 `caml.version`、`caml.build-properties`
  和 `caml.packaging.*` convention plugins。
- 用自定义 Task 替换打包脚本中的 `Exec`/`Sync`/`DefaultTask` 闭包，移除任务执行期
  `Project` 访问；Linux 打包、冒烟、汇总支持 configuration cache。
- 根项目保留 `packageLinux`、`packageWindows`、`collectPackages`、
  `smokeTestPackagedApp` 等同名别名。
- 更新 README、AGENTS、architecture、package、version、Implement、roadmap、TODO、
  HANDOFF、DANGER 文档。

验证：`./gradlew test` 通过；142 个测试类、637 个方法、0 failure/error/skipped；
`packageLinux --configuration-cache`、`smokeTestPackagedApp --configuration-cache`、
`collectPackages --configuration-cache` 通过；`packageWindows --dry-run` 通过。

当时未实施：新版本遮罩按钮动作、更新包下载/签名校验、自更新/回滚、Linux apt/rpm 软件源。

## 2026-12-06 审计修复与文档重写

基线：`7deedcf`。

改动：

- `AuthSession`、`LaunchPlan`、`LaunchCommand`、`GameLaunch` 脱敏；`GameLaunch` 改为类，
  不公开认证会话和完整启动计划；`BackendLaunch.createLaunchPlan` 移除。
- 版本 JSON 缺失 SHA-1 时失败关闭；`map_to_resources` 与 `virtual` 分开处理。
- 未知启动占位符抛出 `launch.placeholderUnresolved`；内容下载缺 SHA-1/MD5 时拒绝。
- `GameProcess.stop()` 增加后代终止、3 秒等待和强制终止；`GameProcess.command()` 脱敏。
- `GameExitClassifier` 对 exit 0 优先判 NORMAL，但保留 crash marker 识别。
- classpath 选项识别补 `--class-path value`、`-classpath=value`。
- 分片下载早期错误关闭响应体；持久化失败 `addSuppressed`；`Error` 不降级为 IOException。
- 整合包实例的实例内容、Mod 图标、启停、更新和内容下载强制 FULL。
- 启动成功后的 `lastInstanceId` 持久化移出 JavaFX 线程。
- 前端默认实例改为数字版本比较；主题 `night` 焦点/边框/危险按钮对比度提高。
- 前端默认值/下载源校验改走 `BackendSettings`/`BackendDownloads` facade。
- ArchUnit 增加前端文件/HTTP/Runtime 和 CAMLVersion 零第三方依赖规则。
- 全面重写 README、AGENTS、CONTRIBUTING、HANDOFF、TODO、DANGER、DIFFER 和 design 文档。

验证：`./gradlew test` 通过；141 个测试类、634 个方法、0 failure/error/skipped。

当时未实施：停止按钮、installer 可信哈希、symlink、journal 断电、并发 refresh、
前端设置回滚、真实客户端矩阵。

## 2026-12-07 无哈希 installer 显式确认

基线：`9947abf`。

- Forge/NeoForge installer 缺少 `.sha1`、OptiFine installer 无哈希时，后端在写入版本目录或
  共享库前暂停，通过 `InstallerApprovalService` 请求前端确认。
- 前端在全局高斯模糊遮罩上显示“停止安装/继续安装”卡片。
- 停止会终止安装，不创建版本、staging 或安装器文件；继续才进入下载/执行。
- OptiFine 在 Forge installer 成功后才安装 base 版本，避免 Forge 确认阶段停止时留下 base。
- 真实客户端冒烟显式自动批准，避免无 UI 环境阻塞。

验证：`./gradlew test` 通过；141 个测试类、637 个方法、0 failure/error/skipped。

## 2026-12-05 ~ 2026-12-06 版本与发布加固

- `CAMLVersion` 统一版本号；`Version` 数字点比较。
- 打包默认 `dev`，未传 `-PcamlVersion` 失败。
- L0.5 发布链路：tag 测试、单一 release、幂等/单调性/tag 指向、latest 控制、校验和回读。
- L1：AUTO/MANUAL、启动/手动检查、GitHub latest、24 小时缓存、提示遮罩、诊断覆盖跳过。

## 2026-12-04 交接基线

- 退出分类、崩溃规则、异常退出卡片。
- 安装 staging、实例锁、共享库事务。
- Java 扫描/托管下载、Linux 五加载器真实客户端冒烟。
- API 七 facade、ArchUnit、CI Linux/Windows 打包。

## 2026-12-03 L0 版本号

- 新增 `CAMLVersion` leaf 模块。
- 关于页、底栏、游戏参数、User-Agent 同源。
- 语言生成器与版本资源生成任务。

## 2026-11 架构整理

- 后端拆分为领域包与七个 facade。
- 前端按页面/控制器/任务分包。
- CAMLUI 结构 CSS 与外部主题令牌。
- CAMLLanguage 只保留 contract/generator/JSON。
- 下载、安装、启动链路补单元/集成测试。

更早的逐提交记录保留在 Git 历史；不再在当前文档维护重复时间线。
