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

## 3. 播放领域模型与状态机（已完成）

- 纯 Dart，不依赖 Flutter UI 或平台插件，位于 `lib/domain/playback/`：
  - `media_request.dart`：`MediaKind`、`MediaRequest`（地址 / 请求头 / 音质 / 格式 / 媒体类型）、`BackendCapabilities`、`PlaybackBackendEvent`（位置 / 缓冲 / 时长 / 播放 / 暂停 / 缓冲中 / 播完 / 失败）与 `PlaybackBackend` 接口。
  - `playback_queue.dart`：`PlaybackQueueItem`、四种播放模式 `PlaybackMode`（`sequential` / `loopAll` / `loopOne` / `shuffle`）、不可变 `PlaybackQueue`（增删 / 插入 / 移动 / 清空 / 确定性乱序路径 / 下一项与上一项索引）。
  - `playback_session.dart`：`PlaybackStatus`（idle / loading / playing / paused / buffering / ended / error）与不可变会话快照 `PlaybackSession`（进度、缓冲、倍速、音量、音质、线路、定时关闭、`SourceIssue` 错误）。
  - `playback_controller.dart`：`PlaybackController` 状态机，所有操作以意图方法暴露（play / pause / seek / next / previous / playAt / setMode / addToQueue / removeAt / moveInQueue / clearQueue / setSpeed / setVolume / setQuality / setRoute / setSleepTimer / checkSleepTimer），通过 `stream` 广播状态；使用代际计数避免异步加载竞态；后端异常统一映射为 `SourceIssue`；定时关闭与上一首 3 秒重播阈值均可注入时钟测试。
- 单测：`test/domain/playback/playback_queue_test.dart`（5 项）、`test/domain/playback/playback_controller_test.dart`（10 项），覆盖播放 / 暂停 / seek 边界 / 切歌 / 四种模式 / 队列增删移动 / 倍速音量归一化 / 定时关闭 / 后端事件与失败分支 / dispose 幂等。
- commit：`5797b41 feat(playback): add pure-Dart playback domain model and state machine`。

## 4. 源配置注册表与首个真实音乐源（已完成）

- `lib/data/sources/registry/source_registry.dart`：`SourceEntry`、`SourceHealth`（失败计数 / 降级 / 冷却）、`SourceRegistry`（单份或批量导入、全量校验、导入导出 JSON、优先级与启用控制、按内容类型取主力源与回退源、失败 / 成功健康度更新）。风控 / 登录失败冷却 60s，连续 3 次网络失败冷却 15s。
- `lib/data/sources/registry/asset_source_loader.dart`：从可注入 `AssetBundle` 装载 `bundledSourceAssets`；符合核心业务层零平台依赖的约束。
- `assets/sources/kuwo.json`：从 `master` 引入的首个真实声明式源配置（酷我，匿名可用、无凭据、无真实站点响应），`pubspec.yaml` 已声明 assets。
- 单测：`test/data/sources/registry/source_registry_test.dart`（5 项），含酷我配置经 `AssetSourceLoader` 装载后，用合成 JSON 夹具 + `FakeTransport` 走通搜索与 `LOSSLESS` 取流（`br=2000kflac`、`rid=12345`），**不访问真实站点**。
- commit：`00f4958 feat(sources): add source registry with bundled kuwo config and offline fixture`。

## 5. 原生平台壳与根目录适配（Android/iOS 已完成，OHOS 待工具链）

- `platforms/android/`、`platforms/ios/`：由官方 Flutter 3.47.9 模板生成的最小可用壳源码，applicationId / bundle id `com.yanliu.yanting`，展示名「砚流」；保留 Gradle Wrapper 源码，忽略本地配置与自动生成文件。
- `scripts/activate_platforms.sh` + `scripts/README.md`：将 `platforms/*` 复制到 Flutter 默认根目录并忽略根目录副本，避免本地配置 / 产物入库。
- `platforms/ohos/README.md`：记录 OHOS 壳生成步骤；当前无 CPF-Flutter SDK / DevEco，未提交未经构建验证的伪壳。
- 根 `.gitignore` 与 `analysis_options.yaml` 同步扩展平台目录规则。
- commit：`fe6edc3 feat(platforms): add Android/iOS native shells and root adaptation script`。

## 6. 三端 Spike 结论与未验证项

- 正式报告见 [docs/Spike报告.md](Spike报告.md)。
- 已实测：官方 Flutter 3.47.9 / Dart 3.13.7 在 Linux 上 `pub get` / `analyze` / `test` 全通（**207 项**）；`flutter build apk --debug` 因缺少 Android SDK 阻塞（`No Android SDK found`）。
- 未验证：Android / iOS / OHOS 真机构建与运行、原生播放与后台 / 通知、WebView 现签与安全存储、SQLite、PiP、脚本源运行时、OHOS 插件版本矩阵；上述能力按能力位默认关闭，不标「已支持」。
