# M1 进展与 Spike 记录

> 基线：`docs/架构方案.md` §2.5 / §10，`docs/Flutter迁移基线清单.md`。
> 状态随 M1 各项完成逐步更新；最终汇总于 M1 收尾。

## 1. 基础设施（已完成）

### 1.1 错误模型与提示

- `lib/core/errors/source_issue.dart`：`IssueKind`、`IssueAction`、`AppException`、`SourceIssue`（network / rateLimited / auth / parse / unsupported / cancelled 工厂）、`NoticeSeverity`、`Notice`。
- 单测：`test/core/errors/source_issue_test.dart`（3 项通过）。
- commit：`6afbdf2 feat(core): add source issue and notice error model`。

### 1.2 脱敏日志

- `lib/core/logging/redacting_logger.dart`：`LogLevel`、`LogEntry`、`LogSink`、`InMemoryLogSink`（环形上限）、`redactSensitive`、`RedactingLogger`。
- 默认对 URL 敏感 query、Cookie / Authorization 头、JSON 敏感字段、key=value、Bearer/Basic、URL userinfo 脱敏。
- 单测：`test/core/logging/redacting_logger_test.dart`（3 项通过）。
- commit：`1057025 feat(core): add redacting logger with in-memory sink`。

### 1.3 设置存储

- `lib/core/storage/key_value_store.dart`：`KeyValueStore` 抽象与 `InMemoryKeyValueStore`。
- `lib/core/storage/shared_preferences_store.dart`：基于 `SharedPreferencesAsync` 的 `SharedPreferencesStore`。
- `lib/core/storage/settings_repository.dart`：`ThemePreference`、`AppSettings`（主题 / 并发 / 同域间隔 / B 站间隔，含范围归一化与非法值回落）、`SettingsRepository`。
- 依赖：`shared_preferences: ^2.5.6`；测试平台 fake 使用 dev 依赖 `shared_preferences_platform_interface: ^2.4.2`。
- 单测：`test/core/storage/settings_repository_test.dart`、`test/core/storage/shared_preferences_store_test.dart`（5 项通过）。
- commit：`c213314 feat(core): add settings storage and repository`。

### 1.4 RequestGateway（网络网关）

- 依赖：`dio: ^5.7.0`（解析为 5.12.0），纯 Dart 网络层不依赖 Flutter。
- 文件：
  - `lib/core/network/gateway_types.dart`：`GatewayRequest` / `GatewayResponse`（状态码、多值 headers、body、最终 URI、耗时）。
  - `lib/core/network/gateway_cancel_token.dart`：`GatewayCancelToken`。
  - `lib/core/network/gateway_transport.dart`：`GatewayTransport` 抽象与传输异常分类（timeout / cancelled / connection / unknown）。
  - `lib/core/network/dio_gateway_transport.dart`：Dio 实现，`validateStatus` 全放行由网关统一映射，取消令牌桥接，重定向记录最终 URI。
  - `lib/core/network/cookie_jar.dart`：`SourceCookieJar` 按源隔离 Cookie；解析 Domain / Path / Max-Age / Expires / Secure / HttpOnly；host-only 与域匹配、路径匹配、过期清理、手动导入（登录 / WebView 同步用）。
  - `lib/core/network/source_identity.dart`：`SourceIdentity` + `SourceIdentityProvider`，身份头仅在 `allowedHosts` 精确/后缀匹配时注入，不覆盖请求自带同名头。
  - `lib/core/network/request_pacer.dart`：`RequestPacer`：
    - 全局并发信号量（默认 48，设置范围 16–96，`configure` 可热更新）。
    - 同 host 最小间隔（默认 80ms，范围 30–500）；B 站族 host 单独间隔（默认 240ms，范围 60–1000）。
    - 失败计数与冷却：按源与站点族（B 站域合并为 `bilibili` 族）记录；429/412 触发指数退避（默认 30s 起，上限 5min）；连续网络失败（默认 3 次）触发短冷却（10s 起）；冷却期快速失败，不重复打网络。
    - 等待 slot / 并发许可 / 重试延迟均支持取消。
  - `lib/core/network/request_gateway.dart`：统一入口：
    - 请求前检查冷却；同 host 节奏 → 并发许可 → 传输，`finally` 释放许可。
    - 注入域匹配身份头与 Cookie Jar（显式 Cookie 保留并拼接在 jar 之后）。
    - 响应 `Set-Cookie` 按源落 Cookie Jar（大小写不敏感匹配）。
    - 仅幂等请求（GET / HEAD，或显式 `idempotent`）自动重试；网络错误 / 5xx 可重试，4xx 与 429 不重试。
    - 错误映射：超时 / 连接失败 → network（可重试）；取消 → cancelled；401/403 → auth；404 → notFound；429/412 → rateLimited 并触发冷却；5xx → network（可重试）；其余非 2xx → unknown；均保留 `statusCode` 与 `sourceId`。
    - 日志只记录方法、脱敏 URL（不含 query）、状态码、耗时与错误分类，不记录 Cookie / Authorization / 请求体 / 响应体。
- 单测（13 项通过）：
  - `test/core/network/cookie_jar_test.dart`（2 项：属性解析、域/路径/安全/过期、按源隔离、跨域拒绝、手动导入）。
  - `test/core/network/request_gateway_test.dart`（9 项：身份与 Cookie 注入及隔离、脱敏日志、同域/B 站节奏、全局并发上限、取消、幂等重试、状态映射、冷却与族隔离、指数退避与网络失败冷却）。
  - `test/core/network/dio_gateway_transport_test.dart`（2 项：Dio 适配器响应头/状态/body 映射、预取消令牌）。
- 说明：`connectTimeout` 使用 Dio 默认 15s；单请求 `timeout` 控制 send/receive 超时。WebView 现签通道（native-first）不在网关内实现，留待 WebViewBridge（M1 Spike 项）。
- commit：`feat(core): add request gateway with pacing and cookie isolation`。

## 2. 声明式源引擎最小闭环

（进行中）

## 3. 播放领域模型与状态机

（待开始）

## 4. 三端 Spike 结论与未验证项

（待汇总）
