# CAML 账号与认证

> 最后核对：2026-12-16。

## 1. 支持范围

| 类型 | 网络 | 凭据持久化 | 启动注入 |
|---|---|---|---|
| 离线账号 | 无 | 用户名、稳定 UUID | 无 |
| Microsoft | OAuth 设备码 + Xbox/Minecraft Services | access/refresh token 加密 | 无 |
| Yggdrasil | 第三方认证服务器 | 可选 access token；密码不保存 | authlib-injector |
| 临时离线用户名 | 无 | 不进入账号列表 | 无 |

密码不落盘、不写日志。refresh token 加密保存；access token 不写入日志。

## 2. 模型与入口

- `Account`：登录接口。
- `AccountService`：列表、默认账号、实例账号、登录、刷新、角色切换。
- `AccountStore`：`accounts.json` 与 AES-GCM 密文。
- `SecretCipher`：`secret.key` 与 token 加解密。
- `UuidCodec`：profile id / UUID 规范化、转换与忽略大小写/横线比较。
- `AuthError`：认证错误码与异常构造的集中入口。
- `AuthHttpClient`：认证链路共用的 HTTP 传输（超时、重定向、User-Agent、JSON/form）。
- `AccountStatus` / `AccountSummary.needsLogin()`：账号凭据可用状态的统一计算。
- `AuthServerService` / `YggdrasilClient`：第三方认证。
- `MicrosoftAuthService`：设备码、Xbox、XSTS、Minecraft Services。
- `AuthlibInjectorService`：固定版本下载、SHA-256 校验、`-javaagent`。
- `BackendAccounts`：前端 facade，只返回 `AccountSummary` 等 DTO。

## 3. 离线账号

- UUID 为 `UUID.nameUUIDFromBytes("OfflinePlayer:" + username)`。
- 同名用户名生成稳定 UUID。
- `OfflineAccount.login()` 生成随机 access token；该 token 只用于本次启动，不持久化。
- `OfflineAccount` 与 `offlineUuid()` 统一去掉用户名首尾空白，避免同名不同 UUID。

## 4. Microsoft

流程：

1. 设备码请求。
2. 轮询 token。
3. Xbox Live 认证。
4. XSTS 授权。
5. Minecraft Services 登录。
6. 许可证检查与 profile 查询。

现状：

- 设备码 token 端点使用 `login.microsoftonline.com/consumers/oauth2/v2.0/token`。
- refresh 与设备码共用同一个 v2.0 token 端点，不再使用 `login.live.com`。
- 许可证检查只判断 items 非空，未精确匹配 `game_minecraft`。
- access/refresh token 加密保存；`StoredAccount`/`MicrosoftSession` 的 `toString()` 脱敏。

## 5. Yggdrasil

- `authserver` metadata、authenticate、refresh、validate。
- 多角色 profile 切换。
- 服务器 5xx/限流按“暂不可用”分类；已有 token 可继续使用。
- authenticate、refresh、validate 的 429 统一为 `YggdrasilUnavailableException`。
- refresh 响应缺少 `availableProfiles` 时，`YggdrasilProfiles` 会保留已知角色并用响应更新同 id
  角色名，多角色列表不再收缩。
- 允许 `http://` 认证服务器，密码/token 可能明文过网；应默认 HTTPS，仅 loopback 例外。

## 6. 凭据存储

- `accounts.json` 保存账号元数据和加密 token。
- `secret.key` 为 32 字节 AES key；AES/GCM/NoPadding、12 字节 IV、128 位 tag。
- 索引损坏时隔离为 `accounts.json.corrupt-*`，再按空列表继续。
- key 缺失/损坏时隔离并重建；旧密文随后无法解密，需要重新登录。
- 账号级 `clientToken` 与 access/refresh 一样经 `SecretCipher` 加密；旧版明文值读取时兼容，
  下一次保存后转为密文。
- `settings.properties` 的 `clientToken` 仅作为 Yggdrasil authenticate 的默认种子，不是账号
  凭据，仍以明文保存。
- key 与密文同在本机目录，未接系统 keychain。

## 7. 默认账号与实例账号

- 实例账号优先，其次全局默认账号。
- `settings.properties` 的 `instanceAccounts` 保存“游戏目录 + 实例 ID → 账号 ID”。
- 游戏位置变化后可检测旧目录绑定并重新套用。
- 旧绑定迁移当前是复制而非删除；检测可能反复提示旧位置。

## 8. authlib-injector

- 固定版本 `1.2.5`，缓存到 `~/.caml/authlib-injector/1.2.5/`。
- 下载后校验 SHA-256；上游 `.sha256` 不可用时首次使用信任（TOFU）。
- 作为 `-javaagent` 注入，不修改版本 JSON 或 classpath。
- 支持用户覆盖 jar 路径。

## 9. 安全边界

- 前端不接触 token 明文；公开登录 DTO 只包含 `AccountSummary`。
- `GameLaunch` 不再公开 `AuthSession`/`LaunchPlan`；`AuthSession`/`LaunchPlan` 已脱敏。
- 同一账号的登录解析、角色切换与 refresh 按账号串行，并通过 refresh 版本号合并并发解析；
  写回前重新读取最新账号，避免后写覆盖先写。
- 删除账号与清理默认/实例绑定不是原子操作。
- 认证服务器预设读取仍有一处在 FX 线程同步读盘。

## 10. 测试

已覆盖：离线 UUID、账号模型、Microsoft 设备码流程、Yggdrasil authenticate/refresh/validate、
账号索引/密钥损坏隔离、auth server store、UUID 规范化、clientToken 加密与旧明文迁移、
并发 refresh 合并、refresh 端点精确断言、多角色保留。
缺口：authlib-injector 服务、HTTP 策略、FX 线程读盘。
