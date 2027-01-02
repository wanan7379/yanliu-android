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

## 2. 声明式源引擎最小闭环（已完成）

### 2.1 实现内容

- 领域实体：`lib/domain/entities/song.dart`、`quality.dart`、`stream_info.dart`。
- 引擎文件（`lib/data/sources/engine/`）：
  - `source_config.dart` / `source_config_parser.dart`：源配置模型与校验（`id`、`displayName`、`group`、`note`、`login`、`kinds`、`qualities`、`vars`、`cookieVars`、`boot`、`search`、`stream`、`lyric` 等）；非法 `kinds` / `qualities` 回退默认值；`search` 仅支持 `regex` / `dom` / `json` 的 `listPath`；`stream.flow` 解析后抛出 `unsupported`。
  - `template.dart`：`fillTemplate` / `fillTemplatedMap`、`SourceVariables`（搜索 / 歌曲 / boot 变量、`${name}`、`${name:path}`、`${name:q}`、自定义 `vars`：uuid / md5uuid / rand、cookieVars 提取与默认值）。
  - `json_path.dart`：JSON 路径解析（嵌套、下标、数组通配、`|` 候选）。
  - `field_processor.dart`：字段清洗管道（固定值、正则捕获、`stripTags`、HTML 实体、`before`、`replace`、`decode: base64`、`thenPattern`、`trim`、`prefix`/`suffix`、默认值/必填）、`thenPath`、coverBase、时长（ms / sec / mmss）、付费标记、体积（字节 / KB / MB / GB / TB）。
  - `extractor.dart`：`RowExtractor`（JSON `listPath` / regex / DOM `items`）、`filter`（`startsWith` / `contains` / `notContains` / `equals`）、`extractRaw`、空 body / 非法 JSON → `parse`。
  - `signer.dart`：`md5` / `sha1` / `sha256` 签名（含 `selfTest` 校验 `SignSpec` 必填）、`wbi` 签名（`WbiSigner` + `NavWbiKeyProvider` 缓存）与 `Signs.apply`。
  - `declarative_source.dart`：`DeclarativeSource.search` / `resolveStream` / `lyric` / `enrichDuration`：
    - 搜索：模板化 URL / params / headers / body，boot 引导（扁平与 step 形式、失败不缓存、重试），签名与 rawQuery，列表提取与字段映射、`coverBase`、`extraFields`、`limit`、取消与重试、日志。
    - 取流：`direct` / `tiers`（声明顺序、`tryAllTiers`、`preferredQuality` 同档/低档、失败回落、参数为空跳档）、`prepare`、`follow`（Range 头与 302 末端）、`playHeaders` / `playHeadersOff`、`qualityBy` / `format` / `sizeFrom`、`probe`、`fallbacks`、`boot` cookie / header、`cookieVars`、缓存与错误分类。
    - 歌词：单步 / 两步（`prepare` / 下载）、`listPath` 候选、`idPath` / `keyPath`、base64、selector / `mustContain`、缺失 id/key / 无歌词 / HTTP 失败返回 null；`enrichDuration` 时长回填。

### 2.2 单测与结果

- `test/data/sources/engine/`：7 个测试文件、**162 项通过**（`source_config_parser_test`、`field_processor_test`、`template_signer_test`、`extractor_test`、`declarative_source_search_test`、`declarative_source_stream_test`、`declarative_source_lyric_test`）。
- 全部使用本地合成夹具与 `FakeTransport`，不访问真实网络、不提交真实站点响应 / 凭据。
- `flutter analyze`：No issues found。

### 2.3 未实现 / 边界（后续里程碑）

- `via` WebView 字段仅解析保留，不执行现签；`decode: migu` 仅识别不实现；`stream.flow` 的 `alt` / `altBodies` / `poll` / `quality` / `urlPath` 等仅解析并报 `unsupported`；`Step` 的 `poll` / `alt` 等未执行。
- `albums` / `feeds` / `albumDetail` / `artist` 等列表与详情语义尚未建模（M2+ 按需补齐）；`enrich` 请求暂不带独立 headers；`raw` / UA 无平台差异分支。
- `thenPath` 只对抓取到的 JSON 字符串生效；`params` 由网关统一编码，模板内应写 `${keyword}`（`:q` 仅用于自行拼接 URL query）。
- 生产源配置加载 / 导入与健康度管理、源注册表不在本节范围（后续 M1 收尾 / M2）。

- commit：`feat(sources): add declarative source engine minimal loop`。

## 3. 播放领域模型与状态机

（待开始；开发已暂停，未完成清单与下一步见 [Flutter迁移进度](Flutter迁移进度.md)）

## 4. 三端 Spike 结论与未验证项

（未执行真机 / 工具链 Spike；当前环境、未验证项与平台壳 / Gitee 状态见 [Flutter迁移进度](Flutter迁移进度.md)，源码级调研结论见 [架构方案](架构方案.md) §2）
