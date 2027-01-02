# 砚听 YanTing · 砚流（Flutter 重写分支）

> 这是砚听 / 砚流的 **Flutter 重写分支** `flutter`，后续作为主力开发分支。
> 旧版 Kotlin + Compose 实现保留在 `master` 仅作功能对照；对照基线为 **0.28.1（`ab2ed50`）**，不再向该分支追加新功能。

## 分支定位

- **从零重写**：不照搬旧 Kotlin 架构、UI 与实现；`master` 只提供功能清单、交互口径和已验证的接口结论。
- **目标平台**：Android、iOS、OpenHarmony（原生鸿蒙）。鸿蒙端允许在部分新特性上落后于 Android / iOS。
- **桌面端**：macOS / Windows / Linux 等桌面平台后续再评估接入。
- **分支关系**：`flutter` 是与 `master` 无共同历史的 orphan 分支，不修改 `master`，发布与打包流程另行制定。

## 技术方向

- 客户端：Flutter（Dart），按功能域分层，界面不感知具体内容源。
- 数据源：统一源接口 + 中间层聚合；可配置化源优先，站点特异签名 / 协议走注册表或受控脚本通道，不把站点逻辑泄漏到界面。
- 目标能力：音乐、视频、MV、有声书、电台、直播六类内容的浏览、搜索、播放与本地偏好管理；具体范围与优先级见 PRD 与迁移基线清单。

## 文档

文档统一使用 Markdown，放在 `docs/`；由 skill 产出的文档以 `docs/*-<skill名称>.md` 命名：

- [docs/PRD-prd-generator.md](docs/PRD-prd-generator.md) — Flutter 重写版产品需求文档（PRD，`prd-generator` 产出）
- [docs/Flutter迁移基线清单.md](docs/Flutter迁移基线清单.md) — `master` 0.28.1 → Flutter 迁移基线（功能对照、优先级与跨端差异）
- [docs/架构方案.md](docs/架构方案.md) — 跨端可行性、技术选型、目录结构与里程碑
- [docs/Flutter迁移进度.md](docs/Flutter迁移进度.md) — 当前迁移进度快照（已完成 / 未完成 / 下一步 / 平台壳与 Gitee 状态）
- [docs/Spike报告.md](docs/Spike报告.md) — 三端工具链 / 真机 Spike 正式报告
- [docs/签名管理.md](docs/签名管理.md) — Android 正式发布签名、证书指纹、覆盖升级门槛与其他签名自主生成策略

协作技能保存在 `skills/`：
- [skills/prd-generator/](skills/prd-generator/) — PRD 生成技能及模板 / 参考
- [skills/executing-plans/](skills/executing-plans/) — 计划执行技能及脚本

## 当前状态

- 已建立 orphan `flutter` 分支，完成 PRD、迁移基线清单与架构方案文档。
- 已建立 Flutter 最小可分析骨架（`lib/`、`pubspec.yaml`、`analysis_options.yaml`、`test/`）：主题切换、go_router 底部五栏壳与占位页；已用 Flutter 3.47.9 验证 `flutter analyze` 无问题、`flutter test` 通过。
- M1 已完成错误模型、脱敏日志、设置存储、RequestGateway、声明式源引擎最小闭环、播放领域模型与状态机、源注册表与首个真实源配置（酷我，离线夹具验证）、Android / iOS 原生壳与根目录适配脚本；`flutter analyze` No issues found、`flutter test` 207 项通过。
- 真机 / 工具链 Spike 报告见 [docs/Spike报告.md](docs/Spike报告.md)；OHOS 壳、Android / iOS 真机验证与原生插件接入待具备外部工具链后补齐（详见 [docs/Flutter迁移进度.md](docs/Flutter迁移进度.md) 与 [scripts/README.md](scripts/README.md)）。暂不进入 M2。
- Android 发布签名已沿用原生版正式 key（`com.yanchi.music`，证书指纹见 [docs/签名管理.md](docs/签名管理.md)）；私钥与口令仅本地存放、不入库，出包用 `scripts/build-android-release.sh`。
- 旧版功能对照、接口验证记录与迁移决策以本分支文档为准；`master` 的 `docs/` 只作历史参考。

## 许可与免责声明

- 代码采用 MIT 许可，详见 [LICENSE](LICENSE)。
- 「砚听」「砚流」名称与图标不在 MIT 授权范围内；修改版请更名换图标。
- 本仓库不包含、不托管、不缓存、不分发音视频内容，不提供下载功能；播放内容由用户启用并配置的来源实时获取，版权归对应站点与权利人所有。
- 接口与签名实现仅用于协议分析、学习与研究；使用风险自负，请遵守所在地法律及各平台服务条款，不得用于批量抓取、绕过会员或付费权益、二次售卖或任何商业用途。
- 权利人不满意请联系仓库 Issue，核实后立即下架相关代码或配置。
