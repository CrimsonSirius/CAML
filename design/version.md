# CAML 启动器版本与更新

> 最后核对：2026-12-16。
> L2/L3 与剩余更新能力见 [roadmap.md](roadmap.md)。

## 1. 当前状态

- L0：版本号统一来源已实施。
- L0.5：发布链路加固已实施。
- L1：AUTO/MANUAL 检查、启动检查、手动检查、GitHub latest、24 小时缓存、失败状态、
  新版本提示遮罩、诊断覆盖跳过检查已实施。遮罩里的“更新”动作尚未绑定。
- L2：更新包下载校验未实施。
- L3：自更新与回滚未实施。

## 2. 版本号来源

`CAMLBackend.version`：

```text
-Dcaml.version
  → caml-version.properties（CAMLBuild 构建期写入 CAMLBackend 资源）
  → dev
```

- 发布打包由 `CAMLBuild/build-logic` 的 `caml.packaging.*` 预编译插件实现，`CAMLBuild` 负责应用；
  根项目保留同名任务别名。`CAMLBuild` 不包含运行时 Java 代码，不被应用模块依赖。
- `caml.version` 插件应用于 `CAMLBackend`，生成 `caml-version.properties`；`caml.packaging` 把打包版本
  注入该任务，保证资源与包名同源。
- 打包上下文（版本、release、JDK、运行时模块、目录布局、被分发项目）由 `camlPackaging`
  扩展统一提供；平台脚本只注册任务并读扩展，不再用 `extra` 传值或传函数。
- 更新检查与结果模型位于 `CAMLBackend.update`；缓存读写使用 Gson。
- `VersionInfo.version()` 返回最终版本。
- `VersionInfo.source()` 返回 SYSTEM_PROPERTY/BUNDLED/FALLBACK。
- `VersionInfo.userAgent()` 统一为 `CAML/<version>`。
- `Version` 负责数字点版本解析、逐段 BigInteger 比较、补零、equals/hashCode。
- `equals` 与 `compareTo` 一致（`1.02` 等于 `1.2`），但 `toString()` **保留原始写法**：关于页与底栏显示的是注入时的文本，便于对照用户实际传入的值与 CI 的 `-PcamlVersion`。该行为由 `VersionTest#keepsOriginalTextForDisplay` 固化。
- `-Dcaml.version` 覆盖时更新检查返回 `SKIPPED`。

## 3. 构建注入

- Gradle 只认 `-PcamlVersion`，默认 `dev`。
- 版本必须是数字和点；`v` 前缀会被去掉。
- 未传入 `-PcamlVersion` 时打包任务失败。
- Gradle 不读取 Git tag；tag 由 CI 解析成 `-PcamlVersion`。
- 非 tag 构建使用 `.github/next-version.txt`，`identity` job 要求大于已发布最高 tag。
- 打包时 `-PcamlVersion` 由 `camlPackaging` 扩展统一注入 `CAMLBackend` 的版本属性任务，
  `caml-version.properties` 与包名取同一个值。
- PowerShell 5.1 需写成 `"-PcamlVersion=1.2.3"`；不带引号会被拆成 `-PcamlVersion` 和 `.2.3`。

## 4. 显示出口

以下出口同源：

- 关于页；
- 底栏；
- 游戏参数 `${launcher_version}`；
- HTTP `User-Agent`（`VersionInfo.userAgent()` 调用点，不写死数量）；
- `BackendStatus.version()`；
- `latest.log` 启动记录。

## 5. 更新检查

`UpdateService`：

- 默认查询 GitHub latest release。
- 更新检查跨平台统一，Linux 与 Windows 走同一套逻辑。
- Linux 没有 apt/rpm 软件源；检查到新版本后不会下载或安装 deb/rpm。
- AUR `caml-launcher-bin` 也不由启动器调用 pacman/AUR helper 更新；AUR 更新由用户通过
  AUR helper 完成。当前 AUR 包尚未发布。
- 24 小时成功缓存，缓存文件 `<data>/cache/update.json`。
- 超时 15 秒，连接超时 10 秒。
- 404 → `update.error.noRelease`。
- 非 2xx → `network.httpError`。
- 无法解析 `tag_name` → `network.responseInvalid`。
- 当前版本不可比较（`dev`）→ 视为有新版。
- `-Dcaml.version` 覆盖 → `SKIPPED`，不发请求、不写缓存。

`UpdateCheckResult.Status`：

- `UP_TO_DATE`
- `UPDATE_AVAILABLE`
- `SKIPPED`

前端：

- 设置页 AUTO/MANUAL；
- 启动后 AUTO 检查；
- 手动检查；
- 失败状态；
- 新版本遮罩。

## 6. 发布侧

- tag 先跑测试。
- 单一 release job。
- 幂等/单调性/tag 指向校验。
- Linux SHA-256 + GPG detached 签名，覆盖 deb/rpm 和 app-image tar.gz。
- CI 在 Arch 容器中构建 AUR 包并上传 artifact，不自动推送 AUR。
- 重复 release 默认失败。
- latest 在后置步骤设置。
- 包版本的 release 段（`-PcamlRelease`，只进包名与包 `Version:` 第二段）：tag 与手动运行为 `1`，
  PR 为 PR 号，分支 push 先解析提交信息里的 PR 号、解析不到才回退 run number。
  Linux 与 Windows 使用同一套规则，同一提交在两个平台产出相同的 release 段。

## 7. 明确未实施

- 顶栏更新徽标。
- 新版本遮罩“更新”按钮的动作绑定。
- 更新包下载、SHA-256/签名校验。
- 自更新、替换、回滚。
- Linux apt/rpm 仓库或包管理器更新委托。
- AUR 实际上传和 Arch 官方仓库源码包（AUR 注册关闭，官方仓库需 Package Maintainer 赞助）。
- Windows 签名、macOS 正式包。
- 系统 keychain。

## 8. 测试

已覆盖：版本解析/比较/补零/相等性、`-D` 覆盖、资源回退、User-Agent、更新缓存、
24 小时过期、404、坏响应、诊断跳过。
缺口：CI 私钥指纹一致性、更新包校验/自更新。
