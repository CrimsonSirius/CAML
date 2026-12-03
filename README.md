# CAML

CAML 是一个基于 **Java 25 + JavaFX** 的 Minecraft 启动器，采用前后端分离的多模块结构。

- **CAMLBackend** —— 纯 Java 核心，负责元数据、下载、账号、Java 检测与游戏启动。
- **CAMLUI** —— 纯 JavaFX + CSS 的组件库，不依赖后端。
- **CAMLLanguage** —— 语言契约、生成器与内置语言资源。
- **CAMLFront** —— JavaFX 界面，只负责展示和交互。

> 规划中：**CAMLVersion** —— 启动器版本号叶子模块，尚未创建，
> 见 [design/version-and-update.md](design/version-and-update.md)。

许可证：[GPL-3.0-only](LICENSE)

---

## 功能

### 已实现

| 领域 | 能力 |
|---|---|
| 元数据 | 解析版本清单、单版本 JSON、规则参数、libraries、asset index、downloads、Java 版本与 Log4j 配置；支持 OS / 架构 / 版本正则 / features 规则与 `inheritsFrom` 合并；网络失败时回退本地缓存 |
| 下载 | 镜像 / 官方 / 自定义三种下载源；SHA-1 校验、`.part` 临时文件与原子移动、断点续传、并发数可调、已有有效文件跳过 |
| 版本安装 | 原版与 Fabric / Quilt / Forge / NeoForge / OptiFine（仅 Forge）安装；本地已安装版本直接复用；支持自定义实例名与版本隔离（完全隔离 / 不隔离）；缺失文件自动补齐 |
| 整合包 | Modrinth `.mrpack` 与 CurseForge `manifest.json` ZIP 搜索、查看与安装为新实例，自动安装依赖加载器并解压 overrides |
| Mod | 通过 Modrinth / CurseForge 官方 API 搜索、分页、查看详情、按加载器和游戏版本分组、显示依赖并下载到实例 `mods` |
| 光影包 | 复用同一套搜索与详情界面，结果下载到实例 `shaderpacks` |
| 资源包 | 搜索结果下载到实例 `resourcepacks`，并可在实例管理中启停 |
| 地图 | 搜索并下载地图压缩包，解压为实例 `saves/<世界名>`，重名自动追加序号 |
| 实例 | 游戏位置侧栏（可添加文件夹）、实例列表与详情、设为当前实例、打开实例文件夹、绑定实例账号；管理 Mod / 资源包 / 存档 |
| 账号 | 离线登录、微软设备码登录、第三方 Yggdrasil（LittleSkin 等）登录；多角色切换；token 加密保存与启动前自动续期；authlib-injector 按需下载并注入；实例账号优先于全局默认账号 |
| Java | 扫描系统 Java、手动添加、从 Adoptium / Zulu 等发行版下载安装；按版本要求自动选择，也可手动指定 |
| 启动 | 启动计划与 classpath 构建、JVM / 游戏参数与占位符、natives 解压、旧版本虚拟资源重建、日志转发与退出码回调 |
| 界面 | 自绘标题栏、缩放与断点布局、外部 CSS 主题（内置 coffee / night）、可复用组件库 |
| 多语言 | 11 种内置语言，自动检测与手动切换，支持系统语言 / 默认语言 / 裸键 / 自定义四类回退 |

### 尚未实现

- 内容与实例的高级管理：Mod 依赖递归安装，整合包更新 / 修复 / 导出，本地整合包导入，
  实例删除 / 重命名 / 复制 / 导出，存档删除 / 备份 / 导入，截图与服务器列表管理
- 游戏运行中的停止按钮、崩溃分析与异常退出分类、启动器隐藏 / 保留 / 关闭策略
- 微软浏览器回调登录、皮肤 / 披风上传、账号头像与导入导出、系统凭据库
- 下载任务的暂停 / 继续入口（断点续传已可用）、内容寻址缓存
- 启动器版本号注入、更新检查与自更新、代码签名、macOS 正式安装包
- 用户自填 CurseForge Key、`CAMLUI` 组件库单元测试

---

## 项目结构

```text
CAML/
├─ CAMLBackend/      纯 Java 核心（不依赖 JavaFX）
│  ├─ src/main/java/    api config metadata instance download auth runtime
│  │                    launch loader mod modpack language theme settings
│  │                    log error io system json
│  ├─ src/main/resources/themes/   内置主题
│  ├─ src/optifineBridge/java/     Java 17 编译的 OptiFine 桥
│  └─ src/test/java/               单元与集成测试
├─ CAMLUI/           JavaFX 控件库与结构 CSS
├─ CAMLLanguage/     语言契约、生成器与内置语言 JSON
├─ CAMLFront/        JavaFX 应用、页面、控制器与异步任务
├─ design/           架构、界面、打包、账号、运行时与变更文档
├─ gradle/           版本目录与打包脚本
├─ packaging/        图标、许可证与 Linux / Windows 打包资源
├─ build.gradle.kts
└─ settings.gradle.kts
```

模块边界、数据目录、并发模型与线程约束见 [design/architecture.md](design/architecture.md)，
这些边界由 `CAMLFront` 的 ArchUnit 测试固化。

---

## 技术栈

| 项目 | 版本 |
|---|---|
| Java toolchain | 25 |
| Gradle | 9.8.2 |
| JavaFX | 25.0.3 |
| Gson / Log4j / TwelveMonkeys WebP | 2.15.0 / 2.26.1 / 3.15.3 |
| JUnit / ArchUnit | 6.1.3 / 1.4.1 |

---

## 构建与运行

需要本机安装 JDK 25。

```bash
# Windows
.\gradlew.bat build
.\gradlew.bat :CAMLFront:run

# Linux / macOS
./gradlew build
./gradlew :CAMLFront:run
```

运行测试：

```bash
# Windows
.\gradlew.bat test
.\gradlew.bat :CAMLBackend:test

# Linux / macOS
./gradlew test
./gradlew :CAMLBackend:test
```

Linux 上运行使用 LWJGL 2 的旧版本还需要 `xrandr` 命令；缺少时启动前会给出应用内提示，
但不阻止游戏启动。详见 [design/runtime.md](design/runtime.md)。

---

## 打包与发布

两种平台都用 jpackage 生成自带裁剪运行时的 app-image，再封装成系统安装包，
构建 JDK 必须是 **Azul Zulu 25**。

```bash
./gradlew packageLinux -PcamlJdkHome=/path/to/zulu-25 -PcamlVersion=1.0.0

.\gradlew.bat packageWindows "-PcamlJdkHome=C:\path\to\zulu-25" "-PcamlVersion=1.0.0"
```

产物位于 `build/packages/linux/`（deb、rpm）与 `build/packages/windows/`（EXE、免安装 zip），
各带 `SHA256SUMS.txt`；`./gradlew collectPackages` 会汇总到 `build/packages/`。

发布包不做代码签名。JDK 选择顺序、WiX 依赖、交叉构建限制、冒烟测试与 CI 流程见
[design/package.md](design/package.md)。

---

## 主题与组件库

`CAMLUI` 只定义结构、字号层级与圆角，颜色全部来自外部主题文件（`~/.caml/themes/*.css`），
内置 `coffee` 与 `night`。

```java
CamlTheme.install(scene);
CamlTheme.applyTheme(scene, Path.of(System.getProperty("user.home"), ".caml/themes/coffee.css"));

CamlCard card = new CamlCard(new Label("启动游戏"), CamlButton.filled("开始"));
```

需要关闭页面切换与按钮缩放动画时，启动参数加 `-Dcaml.reduceMotion=true`。
组件清单与布局规范见 [design/ui.md](design/ui.md)。

---

## 多语言

界面文案全部来自语言文件，前端只引用键并由后端解析：

```java
statusLabel.setText(UiText.tr("home.instance.current", version));
```

内置语言为 `zh_cn`、`zh_tw`、`en_us`、`fn_cn`、`ja_jp`、`ko_kr`、`fr_fr`、`de_de`、
`ru_ru`、`la_la`、`bo_cn`，启动时同步到 `~/.caml/lang/`。

语言文件由生成器产出，不要手工编辑：

```bash
./gradlew :CAMLLanguage:generateTranslation
```

检测、回退策略与新增语言的登记步骤见 [design/architecture.md](design/architecture.md) 第 6.7 节。

---

## 内容下载

Mod、光影包、资源包、地图与整合包共用一套搜索与详情界面，来源为 Modrinth 与 CurseForge
官方 API，不使用下载源镜像。

CurseForge 必须配置 API Key，运行时优先级为 JVM 参数 `-Dcaml.curseforge.apiKey` →
环境变量 `CURSEFORGE_API_KEY` → 构建时写入的编码 Key。本地开发可直接：

```bash
CURSEFORGE_API_KEY='你的Key' ./gradlew :CAMLFront:run
```

发布包使用的 Key 在构建期以混淆形式写入 jar，不构成安全边界，请使用专用 Key。
细节见 [design/architecture.md](design/architecture.md) 第 6.6 节。

---

## 版本与更新

应用内版本号目前固定为 `1.0-SNAPSHOT`，与打包版本号不联动；客户端不检查也不提示新版本。

版本规则的方向是**不从 Git tag 推断**，未显式传入 `-PcamlVersion` 时按 `dev` 处理；
该规则与后续的分级改造（L0 版本号 → 发布链路加固 → 检查提示 → 下载校验 → 签名后自更新）
都尚未实施，仍会继续调整，见 [design/version-and-update.md](design/version-and-update.md)。

---

## 文档

- [design/architecture.md](design/architecture.md)：模块、生命周期、数据目录、并发与边界
- [design/version-download-and-launch.md](design/version-download-and-launch.md)：下载、安装与启动链路
- [design/auth.md](design/auth.md)：账号与认证
- [design/runtime.md](design/runtime.md)：游戏 Java 运行时
- [design/ui.md](design/ui.md)：界面、布局、主题与无障碍
- [design/package.md](design/package.md)：打包、发布与冒烟测试
- [design/version-and-update.md](design/version-and-update.md)：启动器版本号与更新（规划中）
- [design/Implement.md](design/Implement.md)：当前实现情况
- [design/change-log.md](design/change-log.md)：按轮次的改动记录
- [CONTRIBUTING.md](CONTRIBUTING.md)：协作与审查约定
