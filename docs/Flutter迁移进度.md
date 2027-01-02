# Flutter 迁移进度（M1 收尾快照）

> 记录日期：2027-01-02
> 分支：`flutter`（orphan，跟踪 `origin/flutter` → `https://github.com/wanan7379/yanliu-android.git`，未修改 `master`）
> 基准：M1 原暂停快照为 `8bec734` + `ae9a683`；本次在 `29a0087` 之后逐项补齐 M1 剩余尾巴
> 状态：**M1 代码侧已完成**（未进入 M2；真机 / 工具链 Spike 与 OHOS 壳因环境缺失列为待办）

## 1. 当前结论

- M1 已完成：错误模型、脱敏日志、设置存储、RequestGateway、声明式源引擎最小闭环、**播放领域模型与状态机**、**源配置注册表与首个真实音乐源（酷我，离线夹具验证）**、**Android / iOS 原生平台壳与根目录适配脚本**、**Gitee 镜像同步**、**Spike 报告**。
- M1 环境受限项：OHOS 原生壳源码（需 CPF-Flutter SDK / DevEco）、三端真机构建与运行验证、原生播放 / WebView / 后台 / 安全存储 / SQLite / PiP 的插件接入与实机 Spike。
- 质量门禁：`flutter analyze` → **No issues found**；`flutter test` → **207 项全部通过**（原 187 项 + 播放 15 项 + 注册表与酷我离线夹具 5 项）。
- Android 发布签名已接入：`applicationId` 对齐正式包的 `com.yanchi.music`，沿用原生版正式 keystore（公开证书见 `docs/signing/yanting-release-cert.pem`，私钥与口令仅本地存放、不入库）；出包与验签见 [docs/签名管理.md](签名管理.md)。
- 未进入 M2；未验证能力按能力位默认关闭，详见 [docs/Spike报告.md](Spike报告.md)。

## 2. 已完成项与 commit

### 2.1 技能与文档

- `3d77565 chore: initialize flutter rewrite branch`
- `e91c9ef docs: add Flutter rewrite PRD`
- `9c453fc chore: add prd-generator and executing-plans skills`
- `59b4046 docs: add Flutter migration baseline checklist`
- `48b122f docs: add Flutter rewrite architecture plan`
- `ac0bb29 chore: add Flutter minimal project skeleton`
- `5db3186 docs: record M0 skeleton verification results`
- `7261b70 chore: complete prd-generator skill scripts`
- 新增 skill（均在 `skills/`，各单独 commit）：
  - `37b04be chore: add ui-ux-pro-max skill`
  - `635ca97 chore: add frontend-design skill`
  - `dba0163 chore: add api-design-principles skill`
  - `32fba89 chore: add code-review-excellence skill`
  - `6be91ba chore: add code-reviewer skill`
  - `376ee9a chore: add agent-browser skill`
  - `51f0922 chore: add pr-creator skill`

### 2.2 M1 基础设施与引擎

| 项 | commit | 说明 / 测试 |
|---|---|---|
| 错误模型与提示 | `6afbdf2 feat(core): add source issue and notice error model` | `SourceIssue` / `IssueKind` / `IssueAction` / `Notice`；3 项单测 |
| 脱敏日志 | `1057025 feat(core): add redacting logger with in-memory sink` | `RedactingLogger` / `InMemoryLogSink`；3 项单测 |
| 设置存储 | `c213314 feat(core): add settings storage and repository` | `SettingsRepository` / `AppSettings`（主题 / 并发 / 间隔 / B 站节奏，范围归一化）；5 项单测 |
| RequestGateway | `594c030 feat(core): add request gateway with pacing and cookie isolation` | Dio 5.12.0、Cookie Jar 按源隔离、身份头限域注入、全局并发 / 同域节奏 / B 站节奏、失败冷却与 429/412 退避、幂等重试、状态映射、脱敏日志；13 项单测 |
| 声明式源引擎最小闭环 | `8bec734 feat(sources): add declarative source engine minimal loop` | `lib/data/sources/engine/`（配置解析、模板 / 变量、JSON 路径、字段管道、行提取、签名 md5/sha1/sha256/wbi、search / resolveStream / lyric / enrichDuration）；领域实体 `Song` / `Quality` / `StreamInfo`；依赖 `html ^0.15.5`、`crypto ^3.0.5`；7 个测试文件 162 项通过 |

- M1 进展与细节见 [docs/M1进展与Spike记录.md](M1进展与Spike记录.md)（§1 基础设施、§2 声明式源引擎已完成）。

## 3. M1 已完成 / 未完成清单

### 已完成

- [x] 错误模型与提示（`lib/core/errors/source_issue.dart`）
- [x] 脱敏日志（`lib/core/logging/redacting_logger.dart`）
- [x] 设置存储（`lib/core/storage/`）
- [x] RequestGateway 与 Dio 传输适配（`lib/core/network/`）
- [x] 声明式源引擎最小闭环与夹具单测（`lib/data/sources/engine/`、`test/data/sources/engine/`）
- [x] 官方 Flutter 3.47.9（Dart 3.13.7）在 Linux 上 `pub get` / `analyze` / `test` 跑通

### 已完成（本次补齐）

- [x] 播放领域模型与状态机：`lib/domain/playback/`（`PlaybackQueue` / `PlaybackSession` / `PlaybackBackend` / `PlaybackController`，15 项单测）
- [x] 源配置加载 / 注册表与首个真实音乐源：`lib/data/sources/registry/`、`assets/sources/kuwo.json`（酷我，离线合成夹具走通搜索与取流，5 项单测）
- [x] Android / iOS 原生平台壳与适配脚本：`platforms/{android,ios}/`、`scripts/activate_platforms.sh`、`.gitignore` 调整
- [x] 正式 Spike 报告：`docs/Spike报告.md`（逐项记录已实测 / 源码级调研 / 未验证）
- [x] Gitee 镜像同步：见第 5 节，已补 `flutter-mirror.yml` 并实测同步成功
- [x] Android 正式发布签名接入：`applicationId = com.yanchi.music`、`platforms/android/app/build.gradle.kts` release 签名读取被忽略的本地凭据 / 环境变量、`scripts/build-android-release.sh`（指纹与 versionCode 门槛校验）、`scripts/generate-signing.sh`（其他测试签名自主生成）、CI 可选发布作业

### 仍待外部环境（不阻塞纯 Dart 开发）

- [ ] OHOS 原生壳源码生成：需 CPF-Flutter `3.47.9+ohos-1.0.0` 与 DevEco / OHOS SDK，步骤见 `platforms/ohos/README.md`
- [ ] Android 构建与真机 Spike：需 Android SDK（`ANDROID_HOME`）；当前 `flutter build apk --debug` 报 `No Android SDK found`
- [ ] iOS 构建与真机 Spike：需 macOS + Xcode
- [ ] 三端播放 / 后台 / WebView / 安全存储 / SQLite / PiP 插件接入与实机验证，以及插件版本矩阵锁定

## 4. 下一步计划（具备真机环境后）

1. 安装 Android SDK 并执行 `scripts/activate_platforms.sh && flutter build apk --debug`，随后在真机逐项验证播放 / 后台 / WebView / 安全存储 / SQLite / PiP。
2. 获取 CPF-Flutter 3.47.9+ohos-1.0.0 与 DevEco Studio，按 `platforms/ohos/README.md` 生成并补齐 `platforms/ohos/`，执行 OHOS 构建与真机 Spike。
3. 在 macOS 上激活 `platforms/ios/`，验证后台音频、锁屏控制与 WKWebView JS 注入方案。
4. 接入原生播放后端（`just_audio` / `video_player` / `audio_service` / `audio_session`）与 `PlaybackBackend` 实现，锁定三端插件版本矩阵；按需接入 `PlaybackHub` 与源注册表。
5. 真机 Spike 结论回填 [docs/Spike报告.md](Spike报告.md)、[docs/M1进展与Spike记录.md](M1进展与Spike记录.md) 与 [docs/架构方案.md](架构方案.md) §8 / §10，再进入 M2。

## 5. 平台壳与 Gitee 状态

### 平台壳（Android / iOS 已完成，OHOS 待工具链）

- `platforms/android/` 与 `platforms/ios/` 已由官方 Flutter 3.47.9 模板生成并入库；`scripts/activate_platforms.sh` 负责复制到 Flutter 默认根目录，`scripts/README.md` 说明工作流；根目录激活副本被 `.gitignore` 忽略。
- `.gitignore` 已扩展覆盖 `platforms/android/local.properties`、`key.properties`、`.gradle/`、`captures/`、`.cxx/`、`platforms/ios/Pods/`、`.symlinks/`、`Flutter/ephemeral/`、`Generated.xcconfig`、`flutter_export_environment.sh`、`GeneratedPluginRegistrant.*`、`platforms/ohos/oh_modules/`、`build/`、`.hvigor/`、`local.properties`。
- OHOS 壳未生成（无 CPF-Flutter / DevEco / OHOS SDK），见 `platforms/ohos/README.md`；Android 构建因缺少 Android SDK 阻塞；Linux 无 iOS 工具链。

### Gitee 同步（已补，0.28.1 后）

- 原先只有 master 被镜像：`master` 的 `mirror.yml` 只监听 `master/main` 与 `v*` tag，且只推 `HEAD:refs/heads/master`；
  而 Actions 用的是「被推分支上的 workflow 文件」，所以推 `flutter` 从不会触发它。
- 已在本分支补 `.github/workflows/flutter-mirror.yml`：push 到 `flutter` 时推 `HEAD:refs/heads/flutter`（不推 tag，
  tag 属 master 发布流程，两边都推会撞 `already exists`），与 master 那份共用 `GITEE_OWNER / GITEE_REPO / GITEE_TOKEN`
  和同一个并发组 `gitee-mirror`。
- 实测（run 53298079075）：`ae9a683..5c6e081 HEAD -> flutter`，推完 Gitee 上可见 `flutter` 与 `master` 两条分支。
- 仓库地址：`https://gitee.com/wananonline/yanliu-android.git`（owner 是 `wananonline`）。


## 6. 已知限制与未验证项

- 声明式源引擎与酷我真实源配置均仅通过合成夹具与 `FakeTransport` 验证，未访问真实站点；未实现边界见 `docs/M1进展与Spike记录.md` §2.3（`via` 仅解析、`decode: migu` 未实现、`stream.flow` / `Step.poll` 等仅解析报 `unsupported`、`albums` / `feeds` / `albumDetail` 未建模等）。
- 引擎约定：`params` 由网关统一编码，模板中应使用 `${keyword}`（`:q` 仅用于自行拼接 URL query）；`thenPath` 仅对抓取到的 JSON 字符串生效。
- 当前客户端可运行形态仍为 M0 最小骨架（主题切换 + go_router 五栏占位页）；播放领域状态机、源注册表与酷我源配置已就绪，但尚无原生播放后端、播放 UI、平台通道与在线源验证。
- 运行环境：Linux x86_64 root，官方 Flutter 3.47.9 / Dart 3.13.7 可用；无 Android SDK、macOS / iOS 工具链、DevEco Studio / OHOS SDK 与真机 / 模拟器；未打包、未发 Release；未修改 `master`。
- Gitee 镜像已补（本分支 `flutter-mirror.yml`，见第 5 节）；Android / iOS 壳已入库，OHOS 壳待 CPF-Flutter 环境生成。

## 7. M1 收尾确认

- M1 代码侧与文档侧已完成，不进入 M2；真机 / 工具链 Spike 与 OHOS 壳按第 3、4 节待办在具备环境后补齐。
- 本轮逐项提交：`5797b41`（播放领域层）、`00f4958`（源注册表 + 酷我真实源）、`fe6edc3`（Android/iOS 壳与适配脚本）、以及本报告 / 进度文档收尾提交。
- 工作区保持干净，本地 `flutter` 与 `origin/flutter` 同步（待推送）。
