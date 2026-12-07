# 砚听 YanTing

一个只做「搜索 → 实时解析直链 → 播放」的安卓音乐播放器。Kotlin + Compose + Media3。

## 当前状态

- 首个接入源：网易云（官方 `cloudsearch/pc` 搜索 + `interface3` eapi 直链）
- 直链带时效签名，播放前实时解析，不缓存 URL
- 音质按 `jymaster → hires → lossless → exhigh → higher → standard` 降级尝试
- 匿名状态下付费/版权曲目会返回 `404`，App 会明确提示「暂不可用」，不伪装成功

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
