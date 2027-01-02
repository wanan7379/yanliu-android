# M1 三端可行性 Spike 报告

> 记录日期：2027-01-02
> 分支：`flutter`（HEAD 见文末提交列表）
> 对应清单：[架构方案](架构方案.md) §2.5「M1 可行性 Spike 清单」、§8「平台能力矩阵」
> 原则：**未验证能力一律不标「已支持」**，界面按能力位关闭对应入口；本文区分「已实测」「源码级调研」「未验证」。

## 1. 本次验证环境

| 项 | 实际情况 |
|---|---|
| 系统 | Linux x86_64（沙箱容器，root） |
| 官方 Flutter / Dart | **3.47.9 / 3.13.7**（`flutter --version` 实测） |
| Java / Gradle | Java 21、Gradle 可用，但**无 Android SDK**；`flutter build apk --debug` 报 `No Android SDK found. Try setting the ANDROID_HOME environment variable.` |
| Android 设备 / 模拟器 | 无（`adb` 缺失） |
| macOS / Xcode / iOS 设备 | 无（`xcodebuild` 缺失） |
| CPF-Flutter / DevEco / OHOS SDK | 无（`deveco`、`hvigorw` 缺失） |
| 网络 | `pub.dev` 直连偶发停滞，改用 `pub.flutter-io.cn` 镜像补齐缓存后 `pub get --offline` 通过 |

## 2. 版本矩阵与选型结论（源码级调研 + 本地实测）

| 平台 | 目标 SDK 基线 | 壳源码状态 | 构建 / 真机 |
|---|---|---|---|
| Android | 官方 Flutter **3.47.9** | 已入库 `platforms/android/`（模板生成，namespace / applicationId `com.yanliu.yanting`） | ❌ 未构建：缺 Android SDK；需先安装 cmdline-tools 与 API 24+ 平台 |
| iOS | 官方 Flutter **3.47.9** | 已入库 `platforms/ios/`（模板生成，bundle id `com.yanliu.yanting`） | ❌ 未构建：Linux 无 Xcode |
| OpenHarmony | CPF-Flutter **`3.47.9+ohos-1.0.0`** | 未生成（见 `platforms/ohos/README.md`） | ❌ 未验证：无 CPF SDK / DevEco / 设备 |

版本锁定依据见 [架构方案](架构方案.md) §2.1–2.4：官方 Flutter 3.50 支持列表未包含 OHOS，OHOS 必须走 CPF-Flutter 社区适配；3.47.9 是与 CPF-Flutter 最新稳定版对齐的上游版本。

## 3. §2.5 八项逐项结论

| # | Spike 项 | 状态 | 本次证据 / 结论 |
|---|---|---|---|
| 1 | 官方 Flutter 3.47.9 在 Linux 安装、`analyze` / `test` 跑通 | ✅ **已实测** | Flutter 3.47.9 + Dart 3.13.7；`flutter analyze` → `No issues found`；`flutter test` → **207 项全部通过**（含播放状态机、源注册表与酷我离线夹具） |
| 2 | CPF-Flutter 3.47.9+ohos-1.0.0 获取、最小工程构建与真机 | ⬜ **未验证** | 无 CPF SDK / DevEco / OHOS SDK / 设备。OHOS 壳源码未提交，避免伪造不可构建工程 |
| 3 | 三端最小播放：音频/视频、HLS/DASH、后台与通知控制 | ⬜ **未验证** | 已完成纯 Dart `PlaybackController` 状态机与 `PlaybackBackend` 接口（含 15 项单测）；尚未接入 `just_audio` / `video_player` / `audio_service` 及 OHOS 适配，未做真机播放 |
| 4 | 三端 WebView：加载、JS 注入、请求拦截、Cookie 隔离 | 🟡 **部分（仅纯 Dart）** | `SourceCookieJar` 按源隔离与 `RequestGateway` 身份头域注入已有单测；WebView 与现签通道未实现。iOS 无 `shouldInterceptRequest` 等价能力，需 JS 注入适配（源码级调研，见架构方案 §2.3） |
| 5 | 三端安全存储、SQLite、文件选择 / 权限 | 🟡 **部分（仅偏好设置）** | `SettingsRepository` + `SharedPreferencesStore` 已有单测；`flutter_secure_storage`、Drift SQLite、`path_provider` / `file_picker` 均未接入与验证 |
| 6 | PiP / 小窗、屏幕方向、音频焦点与中断 | ⬜ **未验证** | 仅保留 `BackendCapabilities.pip/surface/audioSession` 能力位，未接入原生实现 |
| 7 | 脚本源运行时可行性（JS 引擎 / WebView 桥 / Dart 子集） | 🟡 **源码级结论** | M1 不依赖脚本源，优先声明式源 + 手写源；运行时选型留待 P1 且在具备三端环境后决策；无安全沙箱的运行时不得执行远程脚本 |
| 8 | 插件可用性与版本矩阵锁定（含 OHOS 社区插件） | 🟡 **源码级调研** | 架构方案 §2.2 / §4.5–4.9 列出候选插件与社区适配线索；未在真机锁定版本、未评估 OHOS 社区插件许可证与维护活跃度 |

## 4. 阻塞与待办（进入 M2 / 真机验收前必须补齐）

1. **Android 构建环境**：安装 Android SDK（cmdline-tools + platform-tools + API 24+），设置 `ANDROID_HOME`，执行 `scripts/activate_platforms.sh && flutter build apk --debug`，再在真机验证播放 / 后台 / WebView / 安全存储 / SQLite / PiP。
2. **OHOS 工具链**：获取 CPF-Flutter `3.47.9+ohos-1.0.0` 与 DevEco Studio / OHOS SDK，按 `platforms/ohos/README.md` 生成并补齐 `platforms/ohos/` 壳源码，逐项验证播放、ArkWeb、媒体会话、安全存储与文件权限。
3. **iOS 环境**：在 macOS + Xcode 上激活 `platforms/ios/`，验证后台音频（`AVAudioSession`、background mode）、锁屏控制与 WKWebView JS 注入方案。
4. **插件版本矩阵**：接入 `just_audio` / `audio_service` / `audio_session` / `video_player` / `webview_flutter` / `flutter_secure_storage` / Drift 等时，逐端锁定可用版本并记录许可证与 OHOS 替代方案。
5. **在线源回归**：酷我声明式源当前仅以离线合成夹具验证搜索与取流；真机在线验证需手动触发，不写入凭据、不进入 PR 必跑门禁。

## 5. 当前能力位口径

- **可用（纯 Dart，三端一致）**：声明式源引擎、签名、RequestGateway、错误模型、脱敏日志、设置存储、源注册表、播放队列与状态机。
- **未验证（默认关闭入口）**：所有原生播放后端、后台播放、通知控制、WebView 现签、安全存储、SQLite、文件选择、PiP / 小窗、脚本源运行时、OHOS 适配。

## 6. 关联提交（M1 收尾）

- `5797b41 feat(playback): add pure-Dart playback domain model and state machine`
- `00f4958 feat(sources): add source registry with bundled kuwo config and offline fixture`
- `fe6edc3 feat(platforms): add Android/iOS native shells and root adaptation script`
- 以及本报告与进度文档收尾提交（见 git log）
