# CAML 未实现能力清单

> 唯一未来能力清单；最后核对：2027-01-01。
> 执行优先级与验收状态见本地工作文档 `TODO.md`，当前风险见本地工作文档 `DANGER.md`
> （两者列在 `.gitignore` 中，不随仓库分发，因此这里不提供相对链接）。

状态：**未开始**＝尚未动手；**部分**＝已有基础但缺关键环节；**不做**＝有意取舍。

## 1. 实例与内容

| 能力 | 状态 | 说明 |
|---|---|---|
| 实例删除/重命名/复制/导出 | 未开始 | 当前只查看、切换和内容管理 |
| 存档删除/备份/导入 | 未开始 | 存档页只读，可打开文件夹 |
| 截图管理 | 未开始 | 无入口 |
| 服务器列表/直连/Quick Play | 未开始 | 无入口 |
| Mod 依赖递归安装 | 未开始 | 只展示依赖 |
| 批量更新/删除 Mod | 未开始 | 单个 Mod 更新已通过受管六态任务支持；批量操作、删除仍无入口 |
| 本地 Modpack 导入/导出/修复 | 未开始 | 只能搜索安装 Modrinth/CurseForge |
| 地图/Modpack 大条目取消与残留恢复 | 部分 | 解压有限制和取消，强杀恢复未闭环 |

## 2. 游戏运行与诊断

| 能力 | 状态 | 说明 |
|---|---|---|
| 前端停止按钮 | 未开始 | 后端 `stop()` 已实现强杀 |
| 停止中/已停止状态 | 未开始 | 前端无入口 |
| 后端同实例启动互斥 | 完成 | 后端注册表原子认领会话，保留终态投影；不同实例并行，旧事件按 `sessionId` 隔离 |
| 崩溃报告采集 | 部分 | 已扫描游戏日志、`crash-reports/*.txt` 和 `hs_err_pid*.log`；诊断包/脱敏未实现 |
| 崩溃报告结构化解析 | 未开始 | 当前只做文本规则匹配，不解析 Description、Caused by 或 Mod 列表 |
| 修复建议/重试 | 部分 | 规则分析和卡片已有 |
| 脱敏诊断 ZIP | 未开始 | 需移除 token、代理密码、用户名路径 |

## 3. 账号与认证

| 能力 | 状态 | 说明 |
|---|---|---|
| 同账号 refresh single-flight | 完成 | 账号级锁 + refresh 版本号，合并并发解析，写回前重读最新账号 |
| Microsoft refresh 端点统一 | 完成 | 设备码与 refresh 共用 v2.0 token 端点 |
| Yggdrasil 默认 HTTPS | 未开始 | 当前允许 HTTP |
| 系统 keychain | 未开始 | key 与密文同在本机目录 |
| 认证预设异步加载 | 未开始 | 设置页仍有一处 FX 线程读盘 |
| 多角色 refresh 保留 | 完成 | 已知角色与响应合并，不再收缩 |

## 4. Java 运行时

| 能力 | 状态 | 说明 |
|---|---|---|
| Java 下载解压上限/取消 | 未开始 | 只覆盖下载阶段 |
| Java 临时目录并发隔离 | 未开始 | 名称可能碰撞 |

## 5. 下载与安装

| 能力 | 状态 | 说明 |
|---|---|---|
| Forge/NeoForge 缺失 `.sha1` 失败关闭 | 部分 | 已加用户确认；继续后仍是 ZIP 结构校验 |
| OptiFine installer 可信哈希 | 未开始 | 当前无 SHA-1 |
| 符号链接逃逸防护 | 未开始 | `SafePaths` 只做词法边界 |
| 断电故障注入验证 | 部分 | journal/committed 已 force；仍缺断电故障注入测试 |
| 请求级下载配置快照 | 完成 | 每个后端一个 `DownloadPolicyStore`；提交/入队时捕获 `DownloadTaskSnapshot`，版本、Loader、整合包、内容与启动全链路显式传递；旧入口只在入口读取兼容默认值，显式路径不访问 Store 或设置服务 |
| 受管下载任务生命周期与展示 | 完成 | 普通版本安装、整合包安装、内容详情安装和管理页单个 Mod 更新已接入 `DownloadTask` 六态状态机、单一终态与 FX 交付；`DownloadTaskSnapshot` 与 `ContentInstallTarget` 分别冻结下载策略和安装目标，管理页 Mod 更新使用显式 `ModFile` 而不重读下载策略 |
| 目录级 Mod 状态与启停/更新事务 | 完成 | 显式状态以规范化绝对 `modsDirectory` + 基础文件名持久化；旧 `disabledMods` 兼容保留，`modStateMigrationHistory` 排除已处理记录；正式扫描、启停、更新已接线，跨重启生命周期测试覆盖 T01–T40 |
| 下载/安装任务调度隔离 | 部分 | 后端支持实例锁；前端目录扫描已独立单线程；受管路径覆盖版本安装、整合包安装、内容详情安装与管理页单个 Mod 更新；受管与旧 `runDownload`/`TaskLane.DOWNLOAD` 已统一经 `DownloadChannel` 和唯一单线程 `downloadExecutor` 物理提交，但旧入口仍返回 `AsyncTaskHandle`，未实现通用调度器、跨任务并行、持久队列或跨进程恢复 |
| 共享 NONE 目录物理资源互斥（R7） | 已完成（同 JVM、规范化目录范围） | `ModDirectoryLock` 以规范化绝对 `modsDirectory` 协调启停、Mod 更新、普通 MOD 下载与 OptiFine NONE 共享发布的提交阶段；网络阶段释放目录锁，同 JVM 多 Backend 共享该锁；跨进程、符号链接/挂载点别名与强一致读快照仍不在范围内 |
| 公开兼容下载入口收拢（CAMLdebt A04） | 完成（兼容 API 保留） | 正式版本/内容/管理页入口已使用 `DownloadTaskRunner.startManaged` 与 `ContentInstallTarget`；`DownloadsViewModel.downloadMod`/`downloadContent`/`installModpack` 与 `InstanceContentViewModel.updateInstanceMod` 等公共 `AsyncTaskHandle` 兼容入口仍保留，不得描述为全部六态化 |
| 无用旧 Runner 清理（CAMLdebt A05） | 完成 | `DownloadTaskRunner.start` 与 `Start` 已删除，`startManaged` 保留；旧测试已迁移到 `ManagedDownload`/`DownloadTaskRunner` 受管契约 |
| 统一下载登记与物理提交（CAMLdebt A06b/A06c/A07） | 完成（兼容路径保留） | `DownloadChannel` 单一登记锁、单一 `Entry` 活动集合、两个独立关闭标志和唯一 `executor.execute`；`LegacyDownloadAdapter` 保留旧入口的 `AsyncTaskHandle`/`afterRemoval` 语义；`LegacyDownloadRun`/`attachFuture`/`futureCancelRequested` 已删除。未实现通用调度、并行下载或持久任务恢复 |
| 通用下载调度与并行下载 | 未开始 | 当前受管与旧下载共用单线程 `downloadExecutor`；未实现通用调度器、持久队列或跨任务并行 |
| 自动历史迁移 | 未开始 | 已具备规划、磁盘观察、收集和严格持久化基础设施，但产品策略与自动触发链路未决定；当前没有自动迁移生产调用 |
| 实例与共享库整体发布恢复 | 完成 | `.caml-install` 记录版本发布边界；启动清理未发布 staging，共享库按 additive 缓存保留 |
| staging 残留恢复 | 部分 | 版本/Modpack 已支持启动清理；Mod 更新不完整回滚会保留 staging 恢复资料，但尚无统一启动恢复或跨进程清理 |
| 跨进程与断电恢复专项 | 未开始 | 安装 journal/committed 仅为既有安装路径提供有限恢复；Mod 启停/更新与配置不构成断电原子事务 |
| 非原子移动显式降级 | 部分 | 已降级但文档需持续说明 |
| 更新包下载校验 | 未开始 | L2 |
| 最低支持版本/强制更新 | 未开始 | `releases/latest` 只能表达“有更高版本”，无法表达“旧版已不可用”。需要独立的版本清单（`latest` + `minimumSupported`），用于内置 Key 失效等必须升级的场景 |
| 自更新/回滚 | 未开始 | L3；当前 roadmap 不标“不做” |

## 6. 前端与 UI

| 能力 | 状态 | 说明 |
|---|---|---|
| 设置保存失败回滚 | 未开始 | 多项先改内存后落盘 |
| 旧视图回调取消 | 部分 | ViewModel 跨重建复用，关键页面监听器已释放；`AsyncTaskHandle` 仍缺统一页面作用域 |
| 启动/退出状态文本按当前语言重渲染 | 未开始 | `SessionStatus`/`GameExitNotice` 仍保存预格式化文本 |
| 内容下载进入详情进度页 | 未开始 | 当前在任务中心查看 |
| 新版本遮罩“更新”按钮动作 | 未开始 | 当前按钮未绑定动作，只能关闭 |
| 任务阶段文本按当前语言重渲染 | 未开始 | 遥测保存已翻译字符串 |
| 日志行数上限/批量刷新 | 未开始 | 当前无限追加 |
| 遥测时间窗清理 | 未开始 | 只在 snapshot 清理 |
| 实例页/账号页/Java 管理页测试 | 未开始 | 现有覆盖不足 |
| 单选/窗口按钮/滑块无障碍 | 部分 | 部分控件有角色无值/选中状态 |
| CSS 类名静态检查 | 未开始 | 存在孤立选择器 |

## 7. 发布与工程

| 能力 | 状态 | 说明 |
|---|---|---|
| Windows 签名 | 未开始 | SmartScreen 可能提示 |
| macOS/ARM64 正式包 | 未开始 | 无正式包 |
| AUR `caml-launcher-bin` 发布 | 部分 | tar.gz、PKGBUILD、0BSD、CI `makepkg` 已准备；AUR 注册关闭，尚未实际上传 |
| Arch 官方仓库 `caml-launcher` | 未开始 | 需源码包、系统 Java/JavaFX 依赖和 Package Maintainer 赞助 |
| Linux apt/rpm 软件源或包管理器更新 | 未开始 | 目前只能手动下载 deb/rpm |
| Linux xrandr 依赖声明 | 部分 | deb/rpm 未声明；AUR PKGBUILD 已声明 `xorg-xrandr` |
| 许可证元数据一致性检查 | 未开始 | copyright/spec 需修正 |
| 禁止游戏资源打包断言 | 未开始 | 缺自动检查 |
| GPG 指纹一致性校验 | 未开始 | CI 未比对仓库公钥 |
| 依赖源供应链加固 | 未开始 | 阿里云镜像优先 |
| 后端包无环与前端契约白名单 | 未开始 | 当前 ArchUnit 只检查模块边界，后端仍有两个包级循环簇 |

AUR 状态核对：2026-12-07。新账号注册自 2026-06-15 关闭；2026-07-13 短暂恢复后再次关闭，
截至 2026-12-03 仍无手动开户流程和恢复时间表。`caml-launcher-bin` 的 Release tar.gz、
PKGBUILD 模板、0BSD 许可声明、安装脚本和 CI `makepkg` 校验已准备，但受注册关闭影响，
尚未创建 AUR 包或推送。后续进入 Arch 官方仓库仍需单独的源码包和 Package Maintainer 赞助。

## 8. 真实客户端矩阵

| 组合 | 状态 |
|---|---|
| Linux Fabric | 已通过 |
| Linux Forge | 已通过 |
| Linux NeoForge | 已通过 |
| Linux Quilt | 已通过 |
| Linux OptiFine | 已通过 |
| 原版 | 未验证 |
| Windows | 未验证 |
| 中文/空格路径 | 未验证 |
| 多 Java 版本 | 部分（17/21/25 已用于冒烟） |

## 9. 相关文档

- [architecture.md](architecture.md)
- [version-download-and-launch.md](version-download-and-launch.md)
- [auth.md](auth.md)
- [runtime.md](runtime.md)
- [ui.md](ui.md)
- [package.md](package.md)
- [version.md](version.md)
