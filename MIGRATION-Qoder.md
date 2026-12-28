# 砚流 · 迁移到 Qoder 说明

> 版本基线 **0.24.19（versionCode 306）**，打这个包的时间：2026-12-28。
> 这个目录是可以直接编译的完整工程（不含 `build/`、`.gradle/` 缓存，也不含 `.git`）。

---

## 一、包里有什么

```
砚流-源码迁移-0.24.19/
├── app/ core/ data/ model/ player/ ui/     # Gradle 模块（Kotlin，249 个 .kt）
├── gradle/                                  # 版本目录等 Gradle 配置
├── tools/                                   # 构建与测试脚本（fast.sh 是总入口）
├── keystore/ + keystore.properties          # 发布签名材料（**敏感，见第六节**）
├── local.properties                         # SDK 路径（**必须改**，见第二节）
├── build.gradle.kts / settings.gradle.kts / gradle.properties
├── docs/                                    # 改进清单、声明式源、审计、回归底座、测试报告
└── apk/砚流0.24.19-…apk                      # 当前基线安装包（对照用）
```

模块职责：

| 模块 | 职责 |
|---|---|
| `core` | 网络（OkHttp 工厂/限流阀）、日志、Cookie、WebView 隐藏容器、身份池 |
| `model` | 全站数据模型（统一中间层格式） |
| `data` | 所有内容源实现（手写源 + 声明式 JSON/JS 源引擎）、各 Hub（直播/内容/作者/署名） |
| `player` | 播放引擎（media3）、请求头快照、按主机补 Cookie 的数据源 |
| `ui` | Compose 界面、ViewModel、播放中枢 |
| `app` | 入口、导航、Application、打包配置 |

---

## 二、环境要求（**这台机器上的实际版本**）

| 项 | 版本 | 说明 |
|---|---|---|
| JDK | **17**（实测 17.0.21.1） | 编译目标 `JavaVersion.VERSION_17`，JDK 11 编不过 |
| Gradle | **9.9.3** | 工程**没有** wrapper，靠外部 gradle 可执行文件 |
| Android SDK | platforms 需含 **android-37.2**（compileSdk 37 + compileSdkMinor 2） | 另需 `android-36`、`android-35` 供依赖 |
| build-tools | **36.0.0** 或 `android-37.0` | |
| 内存 | **建议 ≥ 8 GB** | 4 GB 无 swap 时 R8 会压到只剩几十 MB，出包 13–22 分钟，容易 OOM |
| 磁盘 | ≥ 10 GB（Gradle 缓存 + 构建产物） | |

`local.properties` 里现在是旧机器的路径，**必须改**：

```properties
sdk.dir=/你的路径/android-sdk
```

`tools/fast.sh` 顶部的三个路径默认指向旧机器，按需改或用环境变量覆盖：

```bash
export JAVA_HOME=/你的路径/jdk17
export ANDROID_HOME=/你的路径/android-sdk
export GRADLE=/你的路径/gradle-9.9.3/bin/gradle
```

---

## 三、构建与测试命令

统一入口是 `tools/fast.sh`，它按「改动了哪些模块」决定编谁，别直接敲 gradle（会漏掉清锁、跳 lint、配置缓存这些处理）。

```bash
./tools/fast.sh check          # 只编译改动模块（秒级到 1 分半）
./tools/fast.sh test --force   # 跑全部单测（约 4 分钟，**必须带 --force**，否则增量判定会跳过）
./tools/fast.sh apk            # 出发布包（R8，13–22 分钟）
./tools/fast.sh doctor --fix    # 环境体检并自动修（撞锁、缓存、证书）
```

其他参数：`--only <模块>`、`--no-cc`（关配置缓存）。

出包结果：`app/build/outputs/apk/release/app-release.apk`。
版本号在 `app/build.gradle.kts`：`val appVersionName = "0.24.19-" + SimpleDateFormat("MMddHHmm")` 与 `versionCode = 306`。
规则：小功能末位自增、新功能次位自增、大版本首位自增；**不构建 debug，直接出发布包**。

**单测基线：199 个用例 / 1 个固定失败** ——
`DeclarativeSourceTest::喜马拉雅_免费集能取到直链`（站点侧问题，断言既没改也没删）。看到只有它失败就是正常。

---

## 四、这个工程必须知道的几条硬约束

1. **只编 arm64**。`abiFilters` 只有 `arm64-v8a`，模拟器测试另用 x86 的测试包（`build/emu/` 产物），发布包不带 x86。
2. **跳过 lintVital**。`fast.sh` 出包时默认加 `-x lintVitalAnalyzeRelease`，4 GB 机器上 lint 会直接把内存吃干。
3. **配置缓存已开**（`org.gradle.configuration-cache=true`）。改了 build 脚本后第一次会慢，属正常。
4. **Gradle 锁会泄漏**。撞锁时 `fast.sh` 会自动停 daemon + 清锁重试一次，这是修环境不是吞错误。手动清理见 `fast.sh` 的 `clean_locks()`。
5. **UI 口径：暗色 + 橙 `#FF6A1A`（汽水音乐风格）**，禁止线稿风；大字号、圆角卡、单一强调色。
6. **所有内容源必须经中间层**：界面不认具体源、不直接请求源；新增源只实现数据入口。
7. **不做投机实现**：签名/接口行为必须有真实站点实测依据，不复刻算法、不伪造 UA 指纹。

---

## 五、当前进度与坑（读 `docs/砚听-改进清单.md` 的 E1–E42）

最新三条（最近三天的事，Qoder 接手时最容易踩）：

- **E40 直播黑屏**：`NativePlayer` 曾把「播放出错」和「播放成功清红字」接到同一个回调，播成功一次就等于上报一次空错误 → 外层无限重取流 → 把虎牙 CDN 打到 403 → 网页兜底黑屏。已拆成 `onPlayerError` / `onReady`。
- **E41 B 站直播弹幕**：`LiveSource.danmakuFlow()` 默认返回 null（表示该源没有弹幕能力），`LiveHub.danmaku(room)` 是唯一出口。目前只做了 B 站实时，历史弹幕因未登录态字段无法验证而主动未做；斗鱼/虎牙/抖音未开工。
- **E42 抖音回复**：真机移动 UA 下 `www.douyin.com/video/{id}` 会 302 到 `m.douyin.com/share/video/{id}`，那页是纯 SSR、一条接口都不发，且自己拉起 `snssdk1128://` 深链把 WebView 砸成「网页无法打开」。现改为 `HiddenShell.UA_DESKTOP_LINUX` 独立桌面页 + `shouldOverrideUrlLoading` 拦非 http(s) + 按钮文本正则。**桌面 UA 与真机屏幕指纹是否自洽，尚未真机验证**。

未完成清单在 `docs/待办-0.9.0遗留.md` 与改进清单尾部。

---

## 六、签名材料（敏感）

`keystore/yanting-release.jks` 与 `keystore.properties` 都在包里，**这是发布签名私钥**：

- 换机器后只要这两个文件一致，出的包就能覆盖升级已装的砚流；一旦丢了或换了，老用户只能卸载重装。
- **不要把这两个文件提交到公开仓库、不要发给别人、不要传公网网盘**。要分享工程给他人时，先删掉 `keystore/` 和 `keystore.properties`。
- 它们本来就在 `.gitignore` 里（所以不在 Git 历史中），这次是显式塞进压缩包的。

---

## 七、没有打进包里的东西

| 未包含 | 原因 | 需要时怎么办 |
|---|---|---|
| `.git`（93 MB 历史） | 历史里塞了大量早期截图报告，Qoder 索引会变慢；过程记录已在改进清单 E1–E42 里 | 需要历史就在原机器另取 `.git` 目录 |
| `build/`、`.gradle/` | 构建产物与缓存，换机器必须重建 | 直接编译 |
| 历史 APK（约 200 个）、`reports/`、`shots*/`、`取证/` | 交付留档，不是开发所需 | 原工作区仍在 |
| `/home/user/toolchain`（JDK/SDK/Gradle） | 数 GB，且换机器要重装更干净 | 按第二节装 |

---

## 八、接手第一步建议

```bash
# 1. 改 local.properties 的 sdk.dir
# 2. 体检（会顺手修锁、证书、缓存）
./tools/fast.sh doctor --fix
# 3. 编译一遍，确认基线是绿的
./tools/fast.sh check
# 4. 跑单测，确认只有喜马拉雅那一条失败
./tools/fast.sh test --force
# 5. 出包对照 md5（原包 3,888,534 B / fe3908501c7402b2cf88ebb870e6858e）
./tools/fast.sh apk
```

包体积/md5 与 `apk/` 里那份一致，说明工具链对齐了；不一致先查 JDK 版本与 build-tools。
