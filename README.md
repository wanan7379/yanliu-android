# 砚听 YanTing · 砚流

> Android 多源音视频客户端。Kotlin + Compose + Media3，一个 App 里看音乐、视频、MV、有声书、电台、直播六类内容；所有内容源统一走中间层，界面不认识具体站点。
>
> - 显示名 **砚流**，包名 `com.yanchi.music`（项目名仍叫砚听）
> - 当前版本 **0.24.20（vc307）**，只出 release 包，不构 debug
> - **这份 README 只回答**：仓库是什么、怎么出包、去哪看细节。迭代过程与全部决策在 `docs/`

---

## 一、现在是什么样

| 项 | 实际 |
|---|---|
| 内容类型 | 音乐 / 视频 / MV / 有声书 / 电台 / 直播 |
| 点播源 | **30 个** ＝ 4 个手写（网易云、B 站、抖音、懒人听书）+ **26 份声明式配置**（`app/src/main/assets/sources/*.json`，其中 1 个脚本源） |
| 直播源 | 3 个：B 站、虎牙、斗鱼（都走原生播放，斗鱼个别房间回落站方网页） |
| 本地能力 | 本地文件播放、播放队列、后台播放、系统播放卡片（MediaSession + 前台服务）、直播画中画 |
| 中间层 | `ContentHub`（分页 / 合并 / 失败收敛）、`LiveHub`（直播三源混排）、`AuthorHub`（作者主页实体层）、`SourceSlot`（分类主力源） |
| 代码量 | 299 个 Kotlin 文件 / 57,302 行（主 260 / 52,151，测试 39 / 5,151；2026-12-30 复量，含结构重构那一轮拆出的文件） |
| 架构 | 六模块单向依赖：`:model` → `:core` → `:data` → `:player` → `:ui` → `:app`，方向由 `python3 tools/dep_guard.py` 静态守 |
| ABI | **只编 `arm64-v8a`**（`ndk { abiFilters }` 写死），x86 模拟器装不上 |
| SDK | `minSdk 26` / `targetSdk 37` / `compileSdk 37.2` / build-tools 37.0.0 |

### 几条硬规矩（改代码前先看）

1. **界面不许认具体源**。页面只消费统一模型，取数一律走中间层；新增源只实现数据入口，不碰 UI。
2. **不靠猜**。第三方接口的能力（排序、分区、取流、写操作）以真打结果为准；验不出来就明确写「不做」，不留占位。
3. **不留兼容壳**。能删的字段、双实现、过渡壳直接删，不写 `@Deprecated` 双写。
4. **站点特异的签名 / 加密走注册表**（`Codecs` + `Codec`，源自己注册），框架里不留 `when (名字)` 白名单。
5. **分层不许反向**。`:model` 不引任何层，`:data` 不引 `:ui`，界面不直接引声明式引擎内部实现——这三条由脚本查，不靠自觉。

---

## 二、怎么出包

工具链（用环境变量指定，不再写死本机路径）：

```
JDK 17          JAVA_HOME 指向它（AGP 9.5.3 的下限）
Gradle 9.9.3    仓库自带 wrapper（gradlew / gradle/wrapper/*）
Android SDK     ANDROID_HOME 或 local.properties 的 sdk.dir
AGP 9.5.3 · Kotlin / Compose / Serialization 插件 2.5.0（版本统一在 gradle/libs.versions.toml）
```

一条命令（推荐）：

```bash
./tools/fast.sh apk      # 出发布包：清锁 → 跳 lint → 只编 arm64 → 校验产物
./tools/fast.sh test     # :data / :core 单测（改动不涉及这两个模块时默认跳过，要跑加 --force）
./tools/fast.sh check    # 只编译不打包
./tools/fast.sh doctor   # 体检 Gradle 锁 / 内存 / 工具链，--fix 清作废锁

python3 tools/dep_guard.py          # 依赖方向守护：几秒，纯静态，不需要 SDK
./gradlew :ui:testDebugUnitTest     # 界面层纯 JVM 用例（假源跑控制器，不联网）
```

产物：`app/build/outputs/apk/release/app-release.apk`。

手动等价命令：

```bash
ANDROID_HOME=<你的 Android SDK> ./gradlew :app:assembleRelease --no-daemon \
  -x lintVitalAnalyzeRelease -x lintVitalReportRelease -x lintVitalRelease
```

注意三点：

- 4GB 内存的机器**先 `adb emu kill`** 再编译，否则会卡在 "Daemon will be stopped"；长任务用 `setsid nohup ./tools/fast.sh apk > buildlogs/apk.out 2>&1 &`，再 tail 日志。
- 单测基线：`:data` 266 条 + `:ui` 7 条。**打真站点的那批**（`DeclarativeSourceTest`，26 条）在没有外网的环境会红，属环境而非回归；`tools/ci.sh` 第一步先跑依赖方向守护。
- `buildlogs/` 与 `*.apk` 都在 `.gitignore` 里，不进版本库。

---

## 三、版本号与签名

- 版本号规则：小功能 `x.x.x` 末位自增；新功能 `x.x.0` 次位自增；大版本 `x.0.0`。版本名后拼构建时间（`MMddHHmm`）。两处都在 `app/build.gradle.kts`：`appVersionName` 与 `versionCode`。
- 签名：`keystore/yanting-release.jks`（RSA 4096，自签，有效期 10000 天），口令在 `keystore.properties`（**不入 git**）。V2 签名，证书 `CN=YanTing`。
- `applicationId` 从早期版本至今没改过，覆盖安装数据不丢。

---

## 四、目录结构

```
model/    纯数据模型（Song / StreamInfo / LiveRoom / 统一内容模型）
core/     日志、JSON、HTTP 工厂、WebView 桥与身份池、偏好、源开关、HostGate 限流
data/     各源实现（手写 + decl 声明式引擎）、中间层（ContentHub / LiveHub / AuthorHub）、本地库
player/   Media3 播放器、播放中枢 PlaybackHub、前台服务、视频引擎
ui/       Compose 界面（音乐 / 视频 / MV / 直播 / 发现 / 搜索 / 我的）
app/      壳：Activity、Manifest、assets/sources/*.json
```

新增一个源只需两步：在 `data/source/<名字>/` 写一个实现 `MusicSource` 的类；在 `SourceList.builders` 加一行。**页面、ViewModel、内容源列表都不用动**。

---

## 五、文档去哪看

| 文件 | 讲什么 |
|---|---|
| `docs/砚听-改进清单.md` | **唯一入口**：现状、口径、还没做的（直播 `L` 号、声明式源剩余）、出包与验证口径 |
| `docs/砚听-历史实录-归档.md` | 冻结的历史：B0–B50 逐条落地过程、0.14–0.24 逐版实录、模拟器与 WebView 实测 |
| `docs/砚听-声明式源.md` | 声明式源机制怎么用（配置字段、执行器、sign / decode / flow） |
| `docs/砚听-硬编码审计.md` | 硬编码清单与审计结论 |
| `docs/砚听-解析器回归底座.md` | 回归底座与断言脚本 |
| `MIGRATION-Qoder.md` | 工程结构与构建方式的迁移说明 |

---

## 六、来源与许可

- 接口与参数取自 [musicdl](https://github.com/CharlesPikachu/musicdl)（PolyForm-Noncommercial-1.0.0）。
- 本项目为**非商业个人使用**，不得上架应用商店或用于商业分发。
- 各内容源版权归对应站点与权利人所有；本项目只做客户端解析与播放，不托管任何内容。
