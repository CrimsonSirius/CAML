# CAML 贡献指南

本文说明协作方式、提交信息建议、PR 检查与文档规则。提交信息格式是建议，不是硬性规范。

## 分支与协作

- `main`：主分支，保持可构建状态。
- `crimson`：CrimsonSirius 的开发分支。
- `namelessgod2008`：namelessgod2008 的开发分支。

建议在自己的开发分支提交，通过 Pull Request 合入 `main`。`.mailmap` 只用于统一展示和统计，不改写历史。

## 提交信息建议

推荐使用 Conventional Commits：

```text
<type>(<scope>): <summary>
```

常用 type：`feat`、`fix`、`docs`、`refactor`、`perf`、`test`、`build`、`ci`、`chore`、`revert`。

常用 scope：`backend`、`front`、`ui`、`language`、`version`、`auth`、`download`、`instance`、
`launch`、`loader`、`metadata`、`runtime`、`mod`、`theme`、`settings`、`packaging`、`build`、
`docs`、`ci`。

破坏性变更可在 type 后加 `!`，并在 footer 写 `BREAKING CHANGE:`。merge commit 不需要套用该格式。

## Pull Request

PR 描述建议包含：

- 改动目的和用户可见行为；
- 涉及模块和主要文件；
- 验证命令、手动步骤或截图；
- 已知限制、兼容性影响或破坏性变更。

审查重点：

- 是否符合模块边界和现有设计；
- 是否引入不必要的复杂度或无关改动；
- 是否有测试或可复现的验证步骤；
- UI 改动是否覆盖深浅主题、缩放和键盘焦点；
- 是否同步更新相关文档和语言生成器。

## 提交前检查

```bash
./gradlew test
./gradlew :CAMLBackend:test
./gradlew :CAMLFront:test
./gradlew :CAMLBackend:test --tests '*CrashAnalyzerTest'
./gradlew :CAMLFront:run
```

涉及语言文案：

```bash
./gradlew :CAMLLanguage:generateTranslation
```

涉及打包、Java 运行时或发布流程时，按 [design/package.md](design/package.md) 执行对应平台任务。

## 代码与文档约定

- `CAMLBackend` 保持纯 Java，不依赖 JavaFX 或 `CAMLFront`。
- `CAMLFront` 不直接读写文件、发 HTTP 或启动进程；也不直接依赖后端实现类，默认值、校验和
  领域能力应通过 facade/DTO 暴露。
- `CAMLUI` 不依赖后端，结构 CSS 只使用 `-caml-*` 颜色令牌。
- 内置语言 JSON（位于 `CAMLBackend/src/main/resources/lang`）由 `CAMLLanguage` 生成器生成，
  不直接手改 JSON。
- `CAMLVersion` 的 Java 代码只允许依赖 JDK、Gson 与 Log4j API，不引入其他第三方包
  （`ArchitectureBoundaryTest#versionModuleOnlyUsesJdkAndGson` 固化该边界）。
- 不引入第三方 Minecraft 启动库，不提交 Minecraft 客户端、assets、libraries 或游戏资源。

## 文档规则

- `README.md` 只做项目介绍、构建入口和文档导航。
- `design/architecture.md` 是模块边界、生命周期和核心链路的权威描述。
- `design/Implement.md` 是当前实现能力矩阵。
- `design/change-log.md` 只记录已落地改动，历史状态必须标明日期和基线。
- `design/roadmap.md` 是唯一的未来能力清单；`TODO.md` 只维护执行优先级、验收状态和测试矩阵。
- 每份当前事实文档开头写最后核对日期（`YYYY-MM-DD`）；不再逐文档记录基线提交。
- 全局基线提交只在 `README.md` 维护一处：要求每改一次代码同步十几份文档头，必然被遗漏并让标注失真。
- `DANGER.md` 是当前风险登记，`DIFFER.md` 是历史对照快照；两者不得被当作当前功能状态入口。
- `TODO.md`、`DANGER.md`、`DIFFER.md`、`AGENTS.md`、`HANDOFF.md`、`CRASH_ANALYSIS.md`
  是本地工作文档，列在 `.gitignore` 中、不随仓库分发。文档里提到它们时用代码格式，
  不要写成相对链接，否则克隆仓库后会得到失效链接。

提交前避免把构建产物、临时文件、个人配置或无关修改混入提交。
