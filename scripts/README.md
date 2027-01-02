# 原生平台壳适配脚本

Flutter 工具链默认在仓库根目录寻找 `android/`、`ios/`、`ohos/`；本分支把壳源码集中存放在 `platforms/`，避免与构建产物、本地签名配置混在一起。

## 目录约定

| 路径 | 含义 | 是否入库 |
|---|---|---|
| `platforms/android/` | Android 壳源码（Flutter 3.47.9 官方模板生成；namespace `com.yanliu.yanting`，applicationId `com.yanchi.music` 对齐正式发布包） | 是 |
| `platforms/ios/` | iOS 壳源码（Flutter 3.47.9 官方模板生成，bundle id `com.yanliu.yanting`） | 是 |
| `platforms/ohos/` | OpenHarmony 壳源码（待 CPF-Flutter SDK 环境生成，见其 README） | 待补 |
| `android/`、`ios/`、`ohos/`（根目录） | 由脚本复制出的激活副本，仅供本地构建 | 否（`.gitignore` 已忽略） |

## 使用

```bash
# 首次激活（已存在的目标目录不会被覆盖）
scripts/activate_platforms.sh

# 需要从 platforms/* 重新同步时（会先删除根目录副本，请自行备份本地改动）
scripts/activate_platforms.sh --force

# 激活后正常执行 Flutter 命令
flutter pub get
flutter run
```

在 CI 中做 Android debug 构建检查时，同样先执行 `scripts/activate_platforms.sh`，再执行 `flutter build apk --debug`。

## 为什么这样组织

- `README.md` / `架构方案.md` §7 中 `platforms/` 是规划目录；这里把壳源码作为可审查、可提交的资产放入其中。
- 根目录激活副本与 `local.properties`、`key.properties`、`Pods/`、`ephemeral/` 等本地/生成文件一起被忽略，避免凭据或产物入库。
- 壳源码有改动时只改 `platforms/*`，再 `--force` 重新激活；不要把根目录副本直接提交。

## OpenHarmony

OHOS 壳依赖社区 CPF-Flutter SDK（`3.47.9+ohos-1.0.0`）与 DevEco Studio，当前 Linux 环境不具备；在具备环境时按 `platforms/ohos/README.md` 生成后放入 `platforms/ohos/` 并重新激活。

## 签名与发布出包

| 脚本 | 用途 |
|---|---|
| `scripts/build-android-release.sh` | 校验发布证书 SHA-256 与覆盖安装 versionCode 门槛，激活平台壳后构建 release APK / AAB |
| `scripts/generate-signing.sh` | 自主生成开发 / 测试用途的 Android 或 iOS 自签签名文件（产物落在被忽略的 `keystore/`） |

正式发布签名与凭据的保管、CI 注入见 [docs/签名管理.md](../docs/签名管理.md)。
