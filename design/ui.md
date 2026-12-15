# CAML 界面设计

> 最后核对：2026-12-16。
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

- 列表 250ms 刷新。
- 显示任务名、状态、进度、阶段。
- 详情复用下载进度页。
- 取消按钮调用 `DownloadTask.cancel()`。
- 返回任务列表。

已知问题：内容下载创建任务后不自动进入详情；取消/执行器拒绝路径可能让遥测停在 running。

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

### 7.4 Mod / 光影 / 资源包 / 地图 / 整合包

- 搜索、分页、来源选择、游戏版本/加载器过滤。
- 详情页：项目信息、版本列表、依赖展示。
- MOD 详情按游戏版本/加载器分组；光影/资源包/地图/整合包没有同样分组。
- 依赖只展示，不自动递归安装。
- 地图仅 CurseForge；整合包支持 Modrinth `.mrpack` 与 CurseForge ZIP。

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

已覆盖：缩放、窗口尺寸、下载布局、Mod 布局、焦点样式、输入对比度、可选文本、任务中心。
缺口：实例页、账号页、Java 管理页、设置回滚、停止按钮、更新按钮动作、跨页面启动失败提示、
无障碍属性。
