# 砚听 YanTing

> ⚠ **这份 README 停留在早期（只写了三个源的时候），已不作为当前口径。**
> 现在的工程结构与构建方式看 `MIGRATION-Qoder.md`，
> 迭代过程与全部决策看 `docs/砚听-改进清单.md`（E1–E42）。


一个只做「搜索 → 实时解析直链 → 播放」的安卓音乐播放器。Kotlin + Compose + Media3。

## 当前状态

- 已接入三个源：**网易云**（官方 eapi）、**酷我**（波点 App 接口，匿名可拿 flac）、**咪咕**（官方接口，匿名 128k/320k）
- 搜索三源并发合并，同名同歌手去重，结果标注来源
- 播放先走曲目本来的源，拿不到再用「歌名 + 歌手」去其它源找同款，不静默播错歌
- 直链带时效签名，播放前实时解析，不缓存 URL
- 系统播放卡片已接：MediaSession + 前台服务（mediaPlayback），通知栏 / 锁屏 / 蓝牙都能控制，点击回 App
- 后台播放持有唤醒锁（`WAKE_MODE_NETWORK`），避免息屏断流

## 版本号规则

- 小功能：`x.x.x` 自增（如 0.3.1）
- 新功能：`x.x.0` 自增（如 0.4.0）
- 大版本：`x.0.0`（如 1.0.0）
- 版本名末尾拼接构建时间：`yyyyMMddHHmm`

只出 release 包，不再构建 debug。

## 签名

- 证书：`keystore/yanting-release.jks`（RSA 4096，自签，有效期 10000 天）
- 密码与别名：`keystore.properties`（不入 git）
- 发布包包名 `com.yanchi.music`，与旧 debug 包 `com.yanchi.music.debug` 并存互不影响

## 结构

```
core/network      OkHttp 基座、统一 UA
core/crypto       eapi 参数加密（AES-128-ECB + MD5，与上游逐字节对齐）
data/model        Song / Quality / StreamInfo
data/source       MusicSource 接口 + 注册表
data/source/netease  网易云实现
player            Media3 MediaSessionService + 控制器封装
ui/theme          深/浅两套主题，单一强调色 #F5C84C
ui/components     搜索框、歌曲行、迷你播放条
ui/screens        首页、全屏播放页
ui/MusicViewModel 状态与用例
```

新增一个平台 = 在 `data/source/<name>/` 下实现 `MusicSource` 并注册，UI 与播放器不动。

## 构建

```bash
export JAVA_HOME=~/toolchain/jdk-17.0.21.1+2
export ANDROID_HOME=~/toolchain/android-sdk
~/toolchain/gradle-9.9.3/bin/gradle assembleDebug
```

工具链基线：AGP 9.5.3（AGP 9 起 Kotlin 支持内置，不再挂 `kotlin-android` 插件）、Gradle 9.9.3、compileSdk 37.2、build-tools 37.0.0。

产物：`app/build/outputs/apk/debug/app-debug.apk`

## 来源与许可

接口与参数取自 [musicdl](https://github.com/CharlesPikachu/musicdl)（PolyForm-Noncommercial-1.0.0）。
本项目为非商业个人使用，不得上架应用商店或用于商业分发。
