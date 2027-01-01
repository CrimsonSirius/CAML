# CAML 界面设计

> 最后核对：2027-01-01。
> 已知 UI 缺口见 [roadmap.md](roadmap.md) 与 `TODO.md`。

## 1. 设计意图

CAML 使用 Material 风格的层级、圆角、状态色和焦点反馈，但不照搬 Material 组件。
顶栏负责全局导航；下载页和设置页在页面内使用侧栏；主要操作用 filled 按钮。

稳定锚点：

- 顶部主导航始终在窗口顶部。
- 下载/设置子导航属于当前页面，不替换全局导航。
- 关键主操作和返回路径固定；内容区域滚动。

`CAMLUI` 只定义结构、字号、圆角、间距和状态，颜色来自外部 `~/.caml/themes/*.css`。

## 2. 窗口与缩放

- 基准字号由 `UiScale` 计算，窗口尺寸由 `WindowSizePlanner` 规划。
- 断点按窗口宽度切换紧凑/宽屏布局。
- `CAMLFront` 和 `CAMLUI` 结构样式尽量使用 em；仍存在 1.5px、2px、2.75px 和固定 100 半径，
  与“除 1px 描边外全部 em”的旧描述不一致。
- `-Dcaml.reduceMotion=true` 关闭页面切换和控件动画。

## 3. 应用壳层

`MainView`：

- 顶栏主导航：主页 / 下载 / 任务 / 实例 / 设置。
- 页面内容交给 `CamlPageHost`，支持页面与侧栏过渡。
- 全局 `StackPane` 遮罩承载 Java 下载、Java 版本确认、xrandr 提示和崩溃卡片。
- 运行状态按实例从 `GameSessionManager` 查询；语言重建后仍能恢复启动/运行状态。
- 当前页面、设置栏目、下载分类、崩溃卡片和 installer 确认请求由 `MainViewModel`/子 ViewModel 持有；
  语言重建只替换 View 绑定。
- 窗口最小尺寸、最大化状态和退出清理由 `CAMLApplication` 管理。

## 4. 全局遮罩与提示

- Java 下载：进度、取消、关闭。
- Java 版本建议：停止 / 强制启动 / 强制安装。
- xrandr 提示：说明命令和安装建议。
- 异常退出卡片：退出原因、规则分析、打开游戏日志、打开崩溃报告目录、打开启动器日志。
- 无哈希 installer 确认：显示停止安装/继续安装；停止后不保留版本或 staging。
- 崩溃兜底窗口（独立 `Stage`，不属于遮罩）：未捕获异常显示摘要与堆栈，可复制详情后关闭继续使用，
  也可退出启动器；启动期失败只保留"退出启动器"，并附带启动器日志路径。窗口不依赖主题或 CSS。

已知问题：启动失败对话框依赖主页仍在场景；状态和退出消息仍保存为预格式化文本，语言切换后
可能保留旧语言；崩溃卡片已提升到 `MainView`，离开主页及语言重建后仍可见。

## 5. 任务页

- 列表 250ms 刷新；仅当页面可见且存在活动任务时运行时间线，全部终态后停止。
- 显示六态（排队中 / 进行中 / 正在取消 / 已完成 / 失败 / 已取消）、任务名、进度、当前阶段或失败原因。
- 进度与详情页共用 `DownloadTaskPresentation` 投影；未知字节总量且文件数量未知时，活动态使用不定进度，
  终态固定为 0，不再依赖控件初值。
- 详情复用下载进度页；`QUEUED`、`RUNNING` 显示取消按钮，`CANCELLING` 与终态隐藏取消按钮。
- 取消按钮调用 `DownloadTask.cancel()`，不直接改写状态；返回任务列表保留任务记录。

已知问题：内容下载创建任务后不自动进入详情；任务阶段/失败文本在遥测事件到达时翻译，切换语言后不重渲染；
任务列表行本身没有独立取消按钮，需要打开详情后取消。

## 6. 主页

左侧启动表单：

- 实例/版本选择；
- 账号选择；
- 游戏位置；
- 内存、JVM 参数；
- 启动按钮、日志面板。

日志面板：

- 显示分类后的游戏输出；
- 支持复制；
- 启动时清空；
- 用户没有独立“清空”按钮；
- 无行数上限，长日志会持续占用 JavaFX 文本节点。

折叠布局仍为日志保留最小高度，旧文档“折叠后表单占满工作区”不准确。

## 7. 下载页

### 7.1 版本列表

- 按 release / snapshot / old 分类。
- 行显示版本 ID 和发布时间；不显示类型标签。
- 支持搜索、刷新、分页。

### 7.2 下载设置

- 实例名、加载器、loader 版本、API、OptiFine、隔离模式。
- 加载器互斥。
- 实例名异步检查。
- Java 兼容性检查后可显示停止/强制安装/强制启动。

### 7.3 下载进度页

- 标题、副标题、速度卡、进度卡、阶段列表。
- 阶段列表和进度条在同一卡片，整卡滚动；阶段过多时进度条会离开视口，属于待修复布局。
- 版本安装会进入进度页；内容下载当前只在任务中心查看。
- 状态与按钮：

| 状态 | 任务列表状态文案 | 进度页主展示 | 取消按钮 | 内容详情安装按钮 |
|---|---|---|---|---|
| `QUEUED` | 排队中 | 排队中 + 排队提示 | 可用 | 禁用 |
| `RUNNING` | 进行中 | 当前阶段/当前文件 + 进度 | 可用 | 禁用 |
| `CANCELLING` | 正在取消 | 正在取消 + 清理提示 | 隐藏 | 禁用 |
| `SUCCEEDED` | 已完成 | 下载完成（终态进度 1） | 隐藏 | 恢复可用（目标与地址有效时） |
| `FAILED` | 失败 | 下载失败：原因（保留已知进度，否则 0） | 隐藏 | 恢复可用（目标与地址有效时） |
| `CANCELLED` | 已取消 | 下载已取消（保留已知进度，否则 0） | 隐藏 | 恢复可用（目标与地址有效时） |

- 进度投影统一由 `DownloadTaskPresentation` 计算：`QUEUED=0`、`SUCCEEDED=1`；字节总量可信时按字节，
  仍有未完成项时上限 0.99；否则文件数量已知时按完成项比例；`RUNNING`/`CANCELLING` 无法计算时为不定进度，
  `FAILED`/`CANCELLED` 无法计算时为 0。累计栏只在字节总量可信时显示分母，否则仅显示累计已下载量。
- 阶段标记只在真正完成时显示完成；`FAILED`/`CANCELLED` 不把最后一个未完成工作阶段伪造成成功，
  排队直接取消显示 `○` 准备与 `×` 已取消。
- 页面寿命：`onShow()` 刷新并按需启动 200ms 时间线，`onHide()` 停止时间线，`dispose()` 关闭页面作用域并
  停止时间线但不取消真实任务；隐藏后恢复或销毁后重新构造页面时，从同一任务快照得到一致进度与阶段。

### 7.4 Mod / 光影 / 资源包 / 地图 / 整合包

- 搜索、分页、来源选择、游戏版本/加载器过滤。
- 详情页：项目信息、版本列表、依赖展示。
- MOD 详情按游戏版本/加载器分组；光影/资源包/地图/整合包没有同样分组。
- 依赖只展示，不自动递归安装。
- 地图仅 CurseForge；整合包支持 Modrinth `.mrpack` 与 CurseForge ZIP。
- 同一 Mod 文件可能同时出现在多个版本/Loader 分组或筛选重建后的多个按钮中。当前页面按
  `(ModFile, ContentInstallTarget)` 维护活动安装操作，`QUEUED`、`RUNNING`、`CANCELLING` 期间同一目标的
  所有按钮保持禁用，点击入口再次检查活动操作；任务终态只清理自身记录并重新计算当前按钮。
- 安装目标由规范化游戏目录、实例名和隔离模式组成；整合包改名、切换实例、切换游戏目录或隔离配置时
  重新计算按钮，不把不同目录的同名实例合并。页面销毁停止监听并清理操作映射，不取消真实下载。

### 7.5 下载状态只读与页面生命周期

- View 只读取 `DownloadTask.state()`、`DownloadTask.snapshot()` 和不可变 `DownloadTelemetry.Snapshot`，并通过
  `DownloadTask.cancel()` 请求取消；监听器只用于观察终态。View 不得调用 `DownloadTask.Control`、终态直写
  `DownloadTask` 方法、`DownloadTelemetry` 写入/遥测方法，也不得调用精确 owner `DownloadListener` 的
  `onProgress`、`onSummary`、`onPlanRetry`、`onStage`、`notifyStage`、`notifyPlanRetry` 接口方法。
- View 不得直接构造 `DownloadTask`、调用 `DownloadTask.createManaged`、通过 `Control.tryStart` 或绑定取消动作
  获取管理权限，也不得直接访问包内 `DownloadTaskRunner`。下载任务创建、登记、启动裁决和关闭由 ViewModel、
  `DownloadTaskRunner`、`FrontendServices`、`DownloadChannel` 与 `ManagedDownload` 承担；`ArchitectureBoundaryTest`
  对这些 View 边界提供静态规则，合法创建 `DownloadListener` Lambda、读取 `DownloadListener.NONE`、读取快照和
  调用 `cancel()` 允许通过。
- 页面 `dispose()`/`onHide()` 只清理页面监听器、时间线、观察关系和页面作用域，不取消已提交的真实
  `DownloadTask`；任务归属 `DownloadTaskList` 与对应 ViewModel，页面重建后从同一任务快照恢复观察。正式应用
  关闭由 `MainViewModel.shutdown` 进入 `FrontendServices.shutdown`，再经 `DownloadChannel.closeAll()` 关闭下载
  通道，页面释放不得冒充应用关闭协议。
- 当前没有持久化下载任务恢复能力：`DownloadTaskList` 和活动登记均为进程内内存状态，应用重启后不会恢复
  未完成任务或页面操作映射；旧 `AsyncTaskHandle` 兼容入口不生成任务页记录，不得在 UI 文档中描述为可恢复任务。

## 8. 设置页

设置页使用页面内侧栏：

- 游戏：游戏位置、实例、版本隔离。
- Java：自动/手动、扫描、添加、禁用、托管下载。
- 下载：并发、源、自定义 API、解压限制。
- 账号：离线/微软/Yggdrasil、多角色、实例绑定。
- 外观：语言、主题、缩放。
- 启动器：更新检查模式、手动检查。
- 关于：版本、系统、设备、依赖。

已知问题：多项设置先改内存后异步落盘，失败只显示顶部错误，不回滚控件；部分子视图缺少生命周期取消。
新版本提示遮罩的“更新”按钮当前未绑定动作，只能关闭遮罩或从设置页打开项目网站。

## 9. CAMLUI 组件

- `CamlButton`、`CamlCard`、`CamlCheckBox`、`CamlComboBox`、`CamlIcon`、`CamlMemorySlider`、
  `CamlPageHost`、`CamlPasswordField`、`CamlProgressBar`、`CamlRadioButton`、
  `CamlSelectableText`、`CamlSideNav`、`CamlSideNavItem`、`CamlSlider`、`CamlSpinner`、
  `CamlSwitch`、`CamlTextArea`、`CamlTextField`、`CamlTopBar`、`CamlTopNav`、
  `CamlTopNavItem`、`CamlWindowControls`。
- `CamlTheme`、`CamlMetrics`、`CamlMotion` 提供主题安装、尺寸和动效；`CamlMetrics` 按 Scene
  保存缩放，`CamlMetricsScope` 让组件跟随所在场景；结构 CSS 的通用 JavaFX 选择器限定在
  `.caml-root` 下，`.caml-*` 类通过专有命名空间隔离。
- `CamlSelectableText` 支持拖动、双击选词、三击全选、Ctrl/Cmd+A/C；缺换行 API。
- `CamlSlider`/`CamlMemorySlider` 的可写 `valueProperty()` 可绕过 clamp；应改为只读属性或监听 clamp。

## 10. 主题令牌

内置主题：`coffee`（浅色暖灰）和 `night`（深色，默认）。
`coffee`/`night` 各定义 34 个令牌；结构 CSS 实际引用 30 个。

核心令牌：

- `-caml-accent`、`-caml-on-accent`、`-caml-accent-text`、`-caml-accent-container`、
  `-caml-on-accent-container`
- `-caml-neutral`、`-caml-on-neutral`、`-caml-neutral-container`、`-caml-on-neutral-container`
- `-caml-danger`、`-caml-on-danger`、`-caml-on-danger-strong`、`-caml-danger-container`、
  `-caml-on-danger-container`
- `-caml-background`、`-caml-on-background`
- `-caml-surface`、`-caml-on-surface`、`-caml-surface-muted`、`-caml-on-surface-muted`
- `-caml-surface-lowest`、`-caml-surface-low`、`-caml-surface-container`、
  `-caml-surface-high`、`-caml-surface-highest`
- `-caml-border`、`-caml-border-subtle`、`-caml-nav-border`、`-caml-nav-focus-border`、
  `-caml-nav-divider`
- `-caml-inverse-surface`、`-caml-inverse-on-surface`、`-caml-inverse-accent`、
  `-caml-shadow-color`

当前 `night` 已提高 accent、border、danger 文本和导航焦点对比度。透明色作为结构例外保留。

## 11. 焦点与无障碍

- 按钮、导航项、输入框有焦点样式；`night` 导航焦点已可见。
- 单选框当前不参与焦点遍历，设置页只能鼠标操作，属于待修复项。
- 窗口按钮不可聚焦，纯键盘用户无法访问最小化/最大化/关闭。
- `CamlSlider`/`CamlSwitch` 没有完整暴露值/选中状态给辅助技术。
- 输入控件有标签，但部分表单标签未 `setLabelFor`。

## 12. 动效

- 页面切换、侧栏、按钮、开关和滑块使用 `CamlMotion`。
- `reduceMotion` 已覆盖主要动画。
- 页面切换期间旧侧栏没有完全禁用鼠标/焦点，快速切换可能触发旧导航。

## 13. 测试

已覆盖：缩放、窗口尺寸、下载布局、Mod 布局、焦点样式、输入对比度、可选文本、任务中心六态与刷新、
下载进度页六态与重建一致、未知大小多计划进度、排队取消阶段标记、内容详情多按钮一致性、目标切换与
同步重入、页面释放、11 种语言资源契约。
缺口：实例页、账号页、Java 管理页、设置回滚、停止按钮、更新按钮动作、跨页面启动失败提示、
无障碍属性。
