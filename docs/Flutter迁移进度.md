# Flutter 迁移进度（暂停快照）

> 记录日期：2027-01-02
> 分支：`flutter`（orphan，跟踪 `origin/flutter` → `https://github.com/wanan7379/yanliu-android.git`，未修改 `master`）
> 当前代码 HEAD：`8bec734 feat(sources): add declarative source engine minimal loop`（本进度文档随后单独提交）
> 状态：**已暂停开发**（不进入 M2；工作区干净、本地与 `origin/flutter` 同步）

## 1. 当前结论

- M1 已完成：错误模型、脱敏日志、设置存储、RequestGateway（限流 / 冷却 / Cookie 隔离 / 重试）、声明式源引擎最小闭环（搜索 / 取流 / 歌词 / 补时长，夹具单测）。
- M1 未完成：播放领域模型与状态机、`platforms/*` 原生平台壳、三端真机 / 工具链 Spike 验证、真实音乐源接入与源注册表、Gitee 镜像同步。
- 质量门禁：`flutter analyze` → **No issues found**；`flutter test` → **187 项全部通过**（其中声明式引擎 7 个文件 162 项）。
- 开发已按用户要求暂停，不新增功能、不开 M2。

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

### 未完成（后续待办）

- [ ] 播放领域模型与状态机：`lib/domain/playback/`（`PlaybackQueue` / `PlaybackSession` / `PlaybackBackend` 纯 Dart 接口与单测，覆盖播放 / 暂停 / seek / 切歌 / 循环 / 随机 / 队列增删与错误分支）
- [ ] 原生平台壳 `platforms/{android,ios,ohos}` 最小可用工程源码 + Flutter 默认根目录结构适配脚本 / 说明 + `.gitignore` 调整（当前尚未创建 `platforms/`）
- [ ] 三端 Spike 真机 / 工具链验证与正式 Spike 报告（当前仅完成架构方案 §2 的源码级调研；未执行真机 Spike）
- [ ] 源配置加载 / 注册表与首个真实音乐源接入验证（引擎目前仅以合成夹具验证，不含真实站点配置 / 凭据）
- [ ] Gitee 镜像同步（见第 5 节，缺地址 / 凭据，未推送）

## 4. 下一步计划（恢复开发后）

1. 按新增要求补齐 `platforms/*` 原生壳：先更新 `docs/架构方案.md` / `docs/Flutter迁移基线清单.md` 的目录布局与适配说明，再逐端提交最小壳源码；同步更新 `.gitignore`（确保壳源码入库、产物 / 本地配置 / 签名仍忽略）。
2. 实现 `lib/domain/playback/` 播放领域层与单测，并更新 `docs/M1进展与Spike记录.md` §3。
3. 补源配置加载 / 注册表与首个真实音乐源（先离线夹具，再做可选在线验证，不提交凭据与真实大样本）。
4. 具备环境后执行 Spike：Android 构建 / 真机、CPF-Flutter OHOS 工程与真机、macOS 上 iOS 构建；逐项验证播放 / 后台 / WebView / 安全存储 / SQLite / JS 运行时并产出 Spike 报告。
5. 取得 Gitee 仓库地址与安全注入的令牌后，同步 `flutter` 分支（或由维护者调整镜像 workflow 支持 `flutter`）。
6. M1 收尾（更新架构方案里程碑状态与 Spike 报告）后再按计划进入 M2（当前不开 M2）。

## 5. 平台壳与 Gitee 状态

### 平台壳（未完成）

- 仓库尚未创建 `platforms/android`、`platforms/ios`、`platforms/ohos`，也没有 Flutter 根目录适配脚本 / 说明。
- 现有 `.gitignore` 仅覆盖根级 `android/`、`ios/`、`ohos/` 的本地配置与产物路径；新增 `platforms/*` 壳后需要把本地配置忽略规则同步扩展到 `platforms/android/local.properties`、`platforms/android/key.properties`、`platforms/ios/Pods/`、`platforms/ios/Flutter/ephemeral/`、`platforms/ohos/oh_modules/`、`platforms/ohos/build/` 等，同时保证壳源码不被忽略。
- 现有工具链线索：`/data/shared/yanliu-toolchain/{android-sdk,jdk17,gradle-9.9.3}` 存在，但未创建平台工程，未执行 Android / iOS / OHOS 构建或真机验证；Linux 环境无 iOS 工具链，无 DevEco Studio / OHOS SDK 及设备。

### Gitee 同步（未完成，缺地址 / 凭据）

- 仓库内线索（仅存在于 `master` 分支，`flutter` 分支当前无对应 workflow）：
  - `.github/workflows/mirror.yml`：注释写明需要 `vars.GITEE_OWNER`、`vars.GITEE_REPO`（示例 `yanliu-android`）、`secrets.GITEE_TOKEN`，拼出 `https://<owner>:<token>@gitee.com/<owner>/<repo>.git`；仅监听 `master` / `main` 与 `v*` tag，且只推 `master` 与 tags，**不包含 `flutter` 分支**。
  - `.github/workflows/release.yml`：安装包同步也使用同一组 `GITEE_*` 变量 / 密钥。
- 本地检查结果：`git remote -v` 仅有 GitHub `origin`（`https://github.com/wanan7379/yanliu-android.git`）；无 Gitee remote，无本地 Gitee 令牌 / 凭据（`git credential fill` 对 `gitee.com` 无输出）；对推测地址 `https://gitee.com/wanan7379/yanliu-android.git` 执行匿名 `git ls-remote` 要求认证失败。
- 结论：**没有可用的 Gitee 仓库地址与凭据，未向 Gitee 推送**。需维护者提供实际 Gitee 地址与令牌（通过环境变量 / 本地凭据安全提供，不入库）并确认是否同步 `flutter` 分支及是否调整镜像 workflow。

## 6. 已知限制与未验证项

- 声明式源引擎仅通过合成夹具与 `FakeTransport` 验证，未访问真实站点；未实现边界见 `docs/M1进展与Spike记录.md` §2.3（`via` 仅解析、`decode: migu` 未实现、`stream.flow` / `Step.poll` 等仅解析报 `unsupported`、`albums` / `feeds` / `albumDetail` 未建模等）。
- 引擎约定：`params` 由网关统一编码，模板中应使用 `${keyword}`（`:q` 仅用于自行拼接 URL query）；`thenPath` 仅对抓取到的 JSON 字符串生效。
- 当前客户端可运行形态仍为 M0 最小骨架（主题切换 + go_router 五栏占位页），尚无播放器、真实源、播放 UI 与平台通道实现。
- 运行环境：Linux x86_64 root；无 macOS / iOS 工具链，无 DevEco Studio / OHOS SDK 与真机 / 模拟器，无 Android 设备；未打包、未发 Release；未修改 `master`。
- Gitee 镜像未同步（原因见第 5 节）；平台壳未创建（原因：按用户最新指示暂停开发，未开始项不硬提交）。

## 7. 暂停确认

- 已停止新增功能开发，不进入 M2。
- 本进度文档提交后，工作区保持干净，本地 `flutter` 与 `origin/flutter` 同步。
