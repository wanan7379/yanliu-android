# 砚听 YanTing · 砚流

> Android 多源音视频客户端。Kotlin + Compose + Media3，一个 App 里看音乐、视频、MV、有声书、电台、直播六类内容；所有内容源统一走中间层，界面不认识具体站点。
>
> - 显示名 **砚流**，包名 `com.yanchi.music`（项目名仍叫砚听）
> - 最新版本 **[见 Releases](../../releases/latest)**（这份 README 不写死版本号，以 Releases 页为准）
> - 只出 release 包，不构 debug
> - **这份 README 只回答**：仓库是什么、怎么出包、去哪看细节。迭代过程与全部决策在 `docs/`

---

## 一、现在是什么样

| 项 | 实际 |
|---|---|
| 内容类型 | 音乐 / 视频 / MV / 有声书 / 电台 / 直播 |
| 点播源 | **30 个** ＝ 4 个手写（网易云、B 站、抖音、懒人听书）+ **26 份声明式配置**（`app/src/main/assets/sources/*.json`，其中含脚本源） |
| 直播源 | **4 个**：B 站、虎牙、斗鱼、抖音（原生取流优先，个别房间回落站方网页；抖音进房要登录 Cookie） |
| 本地能力 | 本地文件播放、播放队列、后台播放、系统播放卡片（MediaSession + 前台服务）、直播画中画 |
| 中间层 | `ContentHub`（分页 / 合并 / 失败收敛）、`LiveHub`（直播混排）、`AuthorHub`（作者主页实体层）、`ShelfHub`（书架）、`SourceSlot`（分类主力源） |
| 代码量 | 327 个 Kotlin 文件 / 约 61,400 行（含测试与脚本源引擎） |
| 架构 | 六模块单向依赖：`:model` → `:core` → `:data` → `:player` → `:ui` → `:app`，方向由 `python3 tools/dep_guard.py` 静态守 |
| ABI | **只编 `arm64-v8a`**（`ndk { abiFilters }` 写死），x86 模拟器装不上 |
| SDK | `minSdk 26` / `targetSdk 37` / `compileSdk 37.2` |

### 几条硬规矩（改代码前先看）

1. **界面不许认具体源**。页面只消费统一模型，取数一律走中间层；新增源只实现数据入口，不碰 UI。
2. **不靠猜**。第三方接口的能力（排序、分区、取流、写操作、登录态是否真生效）以真打结果为准；验不出来就明确写「不做」，不留占位、不拿推断填空。
3. **不留兼容壳**。能删的字段、双实现、过渡壳直接删，不写 `@Deprecated` 双写。
4. **站点特异的签名 / 加密走注册表**（`Codecs` + `Codec`，源自己注册），框架里不留 `when (名字)` 白名单。
5. **分层不许反向**。`:model` 不引任何层，`:data` 不引 `:ui`，界面不直接引声明式引擎内部实现——这三条由脚本查，不靠自觉。

---

## 二、怎么出包

工具链（用环境变量指定，不写死本机路径）：

```
JDK 17          JAVA_HOME 指向它
Gradle          仓库自带 wrapper（gradlew / gradle/wrapper/*）
Android SDK     ANDROID_HOME 或 local.properties 的 sdk.dir
AGP / Kotlin / Compose / Serialization 版本统一在 gradle/libs.versions.toml
```

常用命令：

```bash
bash tools/build-release.sh         # 出发布包：清锁 → 跳 lintVital → 只编 arm64 → 打印产物
bash tools/build-release.sh --lint  # 要 lint 就加这个（很吃内存）
./tools/fast.sh apk                 # 同上，更短的入口
./tools/fast.sh test                # :data / :core 单测
./tools/fast.sh check               # 只编译不打包
./tools/fast.sh doctor              # 体检 Gradle 锁 / 内存 / 工具链，--fix 清作废锁

python3 tools/dep_guard.py          # 依赖方向守护：几秒，纯静态，不需要 SDK
python3 tools/parser_smoke.py       # 声明式源解析冒烟
bash tools/regress.sh               # 回归断言
```

产物：`app/build/outputs/apk/release/app-release.apk`。

注意三点：

- 4GB 内存的机器**先 `adb emu kill`** 再编译；长任务放后台跑（`run_in_background` 或 `setsid nohup … &`）再 tail 日志，别在前台等。
- `buildlogs/`、`*.apk`、`dist/`、`.probe/` 都在 `.gitignore` 里，不进版本库；`dist/` 里可能有含真会话的登录态导出，尤其不能进库。
- 单测里打真站点的那批（`DeclarativeSourceTest`）在没有外网的环境会红，属环境问题而非回归。

---

## 三、版本号与签名

- **最新版本以 Releases 为准**：<https://github.com/wanan7379/yanliu-android/releases/latest>
  （下面是读取该仓库 latest release 的徽章；私有仓库下徽章可能不显示，直接点链接即可。）

  [![latest release](https://img.shields.io/github/v/release/wanan7379/yanliu-android?label=release&color=orange)](../../releases/latest)

- 版本号规则：小功能 `x.x.x` 末位自增；新功能 `x.x.0` 次位自增；大版本 `x.0.0`。版本名后拼构建时间（`MMddHHmm`）。落在 `app/build.gradle.kts` 的 `appVersionName` 与 `versionCode`。
- 签名：`keystore/yanting-release.jks`（RSA 4096，自签），口令在 `keystore.properties`（**不入 git**）。V2 签名，证书 `CN=YanTing`。
- `applicationId` 从早期版本至今没改过，覆盖安装数据不丢。

---

## 四、目录结构

```
model/    纯数据模型（Song / StreamInfo / LiveRoom / 统一内容模型）
core/     日志、JSON、HTTP 工厂、WebView 桥与身份池、Cookie 罐与登录态打包、偏好、源开关、限流
data/     各源实现（手写 + decl 声明式引擎）、直播与弹幕、中间层（ContentHub / LiveHub / AuthorHub / ShelfHub）、本地库
player/   Media3 播放器、播放中枢、前台服务、视频引擎
ui/       Compose 界面（音乐 / 视频 / MV / 直播 / 发现 / 搜索 / 我的 / 登录 WebView）
app/      壳：Activity、Manifest、assets/sources/*.json
```

新增一个源只需两步：在 `data/source/<名字>/` 写一个实现 `MusicSource` 的类；在 `SourceList.builders` 加一行。**页面、ViewModel、内容源列表都不用动**。能用配置表达的源优先写成 `assets/sources/*.json`（可热更、单份实现）。

---

## 五、文档去哪看

| 文件 | 讲什么 |
|---|---|
| `docs/砚听-改进清单.md` | **唯一入口**：现状、口径、还没做的（直播 `L` 号、声明式源剩余、工程债） |
| `docs/砚听-历史实录-归档.md` | 冻结的历史：逐条落地过程、逐版实录、模拟器与 WebView 实测 |
| `docs/砚听-声明式源.md` | 声明式源机制怎么用（配置字段、执行器、sign / decode / flow） |
| `docs/砚听-硬编码审计.md` | 硬编码清单与审计结论 |
| `docs/砚听-解析器回归底座.md` | 回归底座与断言脚本 |
| `docs/砚流*-测试报告.html` | 各版本的测试报告（浏览器打开） |
| `MIGRATION-Qoder.md` | 工程结构与构建方式的迁移说明 |

---

## 六、来源与许可

- **与 [musicdl](https://github.com/CharlesPikachu/musicdl) 的关系是「参考」，不是「对等」。**
  早期搭骨架时看过它的接口思路与参数习惯（那是 Python 的下载库）。本项目是独立的 Kotlin / Compose 实现：源层、中间层、声明式配置引擎、WebView 现签、直播与弹幕都不来自它，也没有跟它保持同构的目录、类名或调用约定。把它当成「同一套东西的另一个语言版本」、或当成「本项目的上游」来读，都会读错。
- musicdl 采用 PolyForm-Noncommercial-1.0.0；**本项目代码采用 MIT**，全文见 `LICENSE`。
- 作者自身只做**非商业个人使用**：不上架任何应用商店、不售卖、不接广告。这一条讲的是本项目的分发意图，不是对 `LICENSE` 的附加限制。
- 名称「砚流」「砚听」与图标**不在 MIT 授权范围内**。修改版请更名换图标，不要与本项目混淆。
- 各内容源版权归对应站点与权利人所有；本项目只做客户端解析与播放，不托管任何内容。

---

## 七、免责声明

- **不含任何内容。** 仓库里没有任何音视频文件，不托管、不缓存、也不分发媒体资源，并且不提供下载功能；播放时看到的一切内容均由你在设置里启用的来源实时获取，版权归对应站点与权利人所有。
- **接口与签名只是协议分析的结论。** `:data` 里的取流、签名、弹幕等实现，来自对公开网页与客户端行为的观察，用于学习与研究。本项目与任何平台都没有隶属、合作或授权关系，也不被任何平台认可或背书。
- **使用风险自负。** 软件按「现状」提供，不附带任何明示或暗示的担保。因使用、修改或分发本项目导致的账号受限、数据丢失、设备损坏或其他后果，由使用者自行承担。
- **请自行判断合法性。** 遵守你所在地的法律与各平台服务条款；不要用它做批量抓取、绕过会员或付费权益、二次售卖，以及任何商业用途。
- **权利人不满意请联系。** 若你认为本项目侵犯了你的权益，请通过仓库 Issue 说明，核实后会立即下架相关代码或配置。
