# 砚流（砚听）Flutter 重写版产品需求文档（PRD）

## 文档信息

| 项 | 内容 |
|---|---|
| 产品 / 功能名称 | 砚流（砚听）Flutter 重写版 |
| 状态 | Draft（待维护者评审） |
| 作者 | 砚流 Flutter 重写项目组 |
| 利益相关方 | 项目维护者、客户端开发、测试与发布负责人 |
| 创建日期 | 2027-01-02 |
| 最后更新 | 2027-01-02 |
| 版本 | 1.0 |
| 功能对照基线 | `master` 分支 0.28.1（`ab2ed50`） |
| 关联文档 | [Flutter 迁移基线清单](Flutter迁移基线清单.md)、[架构方案](架构方案.md) |

---

## Executive Summary

**One-liner：** 用 Flutter 从零重写砚流，把音乐、视频、MV、有声书、电台、直播六类内容的聚合浏览、搜索、播放与本地管理统一到 Android、iOS 与 OpenHarmony（原生鸿蒙）三端。

**Overview：** 现有 Android 应用（`master` 0.28.1）已经验证了多源聚合、声明式源、内容中间层、视频社交与直播等产品方向，但实现绑定 Kotlin + Jetpack Compose，仅支持 Android arm64，且存在单快照状态（`UiState` 127 字段）、控制器耦合、播放器零测试等结构债。本重写分支以 `master` 仅作功能与交互口径对照，不照搬其架构、UI 与实现细节，建立以 Flutter/Dart 为核心、领域分层、源与界面解耦的新客户端。

重写版的首要目标是保住 0.28.1 已上线能力的完整可用性，在此基础上修复旧架构的可维护性问题，并为 iOS 与原生鸿蒙建立可持续的跨端实现路径。鸿蒙端允许在部分新特性与平台增强能力上落后于 Android / iOS，但核心浏览、搜索、播放、本地偏好与源管理能力必须可用。

**Quick Facts：**

- **目标用户：** 需要在同一客户端内聚合多站点音乐、有声书、电台、视频与直播内容的日常用户
- **核心问题：** 旧版仅 Android、架构耦合重、跨端与持续迭代成本高；用户内容来源分散、播放体验割裂
- **关键指标：** 0.28.1 范围内 P0 / P1 功能在 Android 验收通过率 100%
- **目标发布：** M5 跨端内测（相对里程碑见 §9，具体日期由维护者排期确认）

---

## Table of Contents

1. [Problem Statement](#problem-statement)
2. [Goals & Objectives](#goals--objectives)
3. [User Personas](#user-personas)
4. [User Stories & Requirements](#user-stories--requirements)
5. [Success Metrics](#success-metrics)
6. [Scope](#scope)
7. [Technical Considerations](#technical-considerations)
8. [Design & UX Requirements](#design--ux-requirements)
9. [Timeline & Milestones](#timeline--milestones)
10. [Risks & Mitigation](#risks--mitigation)
11. [Dependencies & Assumptions](#dependencies--assumptions)
12. [Open Questions](#open-questions)
13. [Stakeholder Sign-Off](#stakeholder-sign-off)
14. [Appendix](#appendix)

---

## Problem Statement

### The Problem

用户的内容消费分布在多个平台：音乐曲库、有声书、电台、MV、短视频与直播间各有独立应用，切换成本高、收藏与播放历史割裂。砚流通过统一内容模型、多源聚合与本地偏好管理解决这一问题，但旧版实现正面临三个瓶颈：

1. **单平台绑定：** 仅有 Android 实现，iOS 与原生鸿蒙用户无法使用；大量业务逻辑依赖 Android 平台组件（Media3、WebView、Android 生命周期、PiP 等），无法直接复用。
2. **架构演化困难：** `UiState` 单快照 127 字段、全仓 `.copy(` 约 372 处、`AppActions` 93 个回调（见 `master` 的 Q5 / Q8 / Q9），新增功能需要同时改状态、控制器、多个界面与动作装配层；播放器模块（`:player`）无自动化测试，跨端扩展风险高。
3. **跨端能力差异未被产品化：** 站点签名、隐藏 WebView 现签、系统画中画、后台播放、弹幕与直播取流等能力在 Android / iOS / OpenHarmony 上并不等价；旧版没有统一的能力声明、降级与用户提示模型，直接迁移会造成“按钮在但点了没用”的假入口。

### Current State

`master` 0.28.1 是当前功能基线：

- 六类内容：音乐、视频、MV、有声书、电台、直播。
- 30 个点播源 = 4 个手写源（`netease`、`bilibili`、`douyin`、`lrts`）+ 26 份声明式配置（含脚本源）；直播 4 源（B 站、虎牙、斗鱼、抖音）。
- 中间层：`ContentHub`（分页、主力源优先、发现 `fanOut` / 失败收敛 / 游标）、`LiveHub`（混排 / 分区 / 关注 / 开播状态轮询）、`AuthorHub`、`ShelfHub`、`SourceSlot` 六类主力源槽与 `PlaybackHub`。
- 页面：底部五栏（发现 / 音乐 / 我的 / 视频 / 直播）+ 搜索（歌曲 / 听书 / 电台 / MV / 视频）+ 专辑页 + 音乐人页 + UP 主 / 主播主页 + 全屏音乐播放页 + 视频流 + MV / 全屏播放页 + 直播间 + 本地音乐 + 收藏 / 歌单 / 历史 / 缓存 / 日志 / 设置 / 内容源管理。
- 已知结构质量债 Q1–Q12 只作为反例参考，不作为新项目待迁移的代码资产。

### Impact

**User Impact：**

- 用户无法在 iOS / 原生鸿蒙设备上使用同一套内容聚合能力；Android 端的已有用户也受旧架构迭代速度拖累。
- 站点接口变更、登录态失效、风控限流等问题常在界面层表现成模糊失败，旧版已开始通过 `SourceIssue`、`Notice`、失败分族冷却收口，但跨端后若不复用这套产品语义会再次退化。

**Business / Project Impact：**

- 重写成本集中在客户端；不重做服务端（项目无自有后端），但需重新实现源解析、协议签名、播放与存储链路。
- 一次架构设计决定后续 Android / iOS / OpenHarmony 三端的维护成本；若照搬旧 `UiState` 与“界面认具体源”的模式，Flutter 化只会获得跨平台外壳，无法获得长期收益。

### Why Now

- Flutter 在 Android / iOS 上已是成熟选项；OpenHarmony 社区适配线（CPF-Flutter）已有稳定版本与官方插件适配仓，具备启动可行性，但版本与插件生态仍在演进，适合尽早建立隔离层、持续验证，而非等生态“完全成熟”后再追。
- 0.28.1 已把声明式源、中间层与多类内容能力跑通，产品边界相对清晰；此时重写可把“已验证的产品语义”和“需要重新设计的架构”分开，避免在旧代码上继续叠加新平台分支。

---

## Goals & Objectives

### Project Goals

1. **G1 建立主力分支：** `flutter` 成为后续主力开发分支；`master` 只读对照、不再追加功能，不改写 `master` 历史。
2. **G2 保持 0.28.1 功能可用性：** 按 [Flutter 迁移基线清单](Flutter迁移基线清单.md) 逐项对照，所有标为 P0 / P1 的保留功能在 Android 验收通过；明确不做的旧功能（视频点赞 / 投币 / 收藏 / 关注、字幕、发弹幕等）不伪装实现。
3. **G3 三端可持续：** Android 与 iOS 共享主要 Dart 业务代码；OpenHarmony 使用同一套 Dart 业务层与适配插件，允许特性滞后；平台差异通过能力位、适配器与明确降级表达。
4. **G4 源与界面解耦：** 界面只消费领域模型与能力位，不识别具体站点；站点协议进入手写源、声明式配置或受控脚本通道；新增源不修改页面代码。
5. **G5 可验证、可维护：** 核心解析、分页中间层、播放状态机、网络节奏与存储迁移具备自动化测试；`flutter analyze` 与核心测试进入门禁；不靠“看起来能跑”做交付。

### User Goals

1. 在一个客户端里发现、搜索并播放多来源的音乐、有声书、电台、视频与直播内容。
2. 播放、收藏、歌单、历史、本地音乐与设置在三端保持一致的使用心智，不在平台切换后重新学习。
3. 对失败、限流、版权、登录态失效、平台能力不支持等情况得到明确说明与可行替代（重试、换源、网页兜底、隐藏不可用入口）。
4. 登录态、Cookie、源配置等敏感数据仅在本机保存，导出与导入由用户主动触发，不在日志或界面泄露。

### Non-Goals

- 不照搬 `master` 的 Kotlin / Compose 模块划分、单快照 `UiState`、93 个回调装配方式与旧 UI 视觉细节。
- 不建设自有后端、账号系统、云同步、内容托管、内容缓存分发或下载功能。
- 不实现绕过会员 / 付费 / DRM / 地区限制的能力，不保证第三方站点接口长期稳定。
- 首版不包含桌面端（macOS / Windows / Linux）；待移动三端稳定后单独立项评估。
- 不做系统级开播推送通知、商业化广告、推荐算法服务端化。
- 首版不承诺自动迁移 `master` 的本地偏好 / 收藏 / 登录态数据（作为开放问题单列）。

---

## User Personas

### Primary Persona: 多源内容重度用户

**Demographics：**

- 年龄范围：18–40 岁
- 角色：学生 / 通勤上班族 / 自由职业者
- 技术熟练度：中到高，愿意配置内容源、导入登录态与切换主力源
- 地区：中文互联网环境为主

**Behaviors：**

- 通勤与碎片时间听歌、听书、听电台；晚间刷 MV、视频流与直播。
- 对单一平台曲库不全敏感，习惯在多个来源间切换或“换源找同款”。
- 会调整网络节奏、清晰度、倍速、弹幕与播放设置，关注失败原因。

**Needs & Motivations：**

- 一个入口聚合六类内容，搜索与发现不要重复跳转。
- 播放稳定、可后台、可续播，失败时知道为什么以及怎么恢复。
- 数据在本机，登录态与源配置可自己管理、导入导出。

**Pain Points：**

- 多个 App 之间切换，收藏与历史分散。
- 某些源被风控 / 下架后整页空白或只给一句“失败”。
- 跨设备（Android 手机 / iPhone / 鸿蒙设备）无法使用同一产品。

**Quote：** “我不要求一个源什么都有，但别让我在每个页面重新找入口，也别在不能用的时候假装按钮有用。”

### Secondary Persona: 跨设备普通用户

**Demographics：**

- 年龄范围：16–45 岁
- 角色：普通消费者，使用 Android、iPhone 或 HarmonyOS 手机
- 技术熟练度：低到中，使用默认配置，不常改设置

**Behaviors：**

- 打开即看推荐、搜索想听/想看的名字、点开即播。
- 在通勤、睡前、休息时使用后台播放、定时关闭、画中画（设备支持时）。
- 遇到复杂配置会放弃，需要合理默认值与清晰空态。

**Needs & Motivations：**

- 开箱可用、界面清晰、操作可预期。
- 跨端体验基本一致，但接受鸿蒙端部分高级特性稍晚提供。

**Pain Points：**

- 设置项过多、失败文案技术化。
- 某个平台缺少功能时不说明原因，或给了不可点的入口。

**Quote：** “我只想点开就能听、能看；不能用的功能告诉我原因，不要让我猜。”

### Tertiary Persona: 项目维护者 / 源配置作者

**Demographics：**

- 角色：开源维护者、愿意写 JSON / JS 源配置的高级用户
- 技术熟练度：高

**Behaviors：**

- 新增 / 修复内容源，跑解析回归与来源探测。
- 排查站点风控、签名、登录态与播放失败。

**Needs & Motivations：**

- 新源不改 UI；配置错误有明确字段与行号提示；解析器可离线回归。
- 日志可定位问题但不泄露 Cookie / Token。

**Pain Points：**

- 站点逻辑散落界面与控制器；一次改版要全局搜索。
- 真实站点测试不稳定，CI 经常红。

---

## User Stories & Requirements

### Epic A：应用外壳与导航（App Shell）

#### Must-Have Stories (P0)

##### Story A1：五栏主框架与全局播放条

**User Story：**
```
作为普通用户，
我想要在发现、音乐、我的、视频、直播五个主栏目间切换，并随时回到正在播放的内容，
以便不迷失在多层页面里。
```

**Acceptance Criteria：**

- [ ] Given 应用启动完成，When 无覆盖页，Then 底部显示五个主栏目且可切换，选中态明确。
- [ ] Given 有正在播放的音频，When 位于非播放主屏页面，Then 显示全局迷你播放条并可展开全屏播放页。
- [ ] Given 处于搜索页或详情覆盖层，When 返回，Then 逐层回到来源页，不错误退出应用。
- [ ] Edge case：无网络 / 无可用源时，主框架仍可进入设置与内容源页进行恢复。

**Priority：** Must Have (P0)  
**Effort：** M  
**Dependencies：** 路由方案、播放枢纽、主题系统

##### Story A2：深浅主题与自适应布局

**User Story：**
```
作为跨设备用户，
我想要应用跟随系统或手动切换深色 / 浅色主题，并在横屏、刘海屏与手势条设备上正常布局，
以便在不同设备上都看得清、点得准。
```

**Acceptance Criteria：**

- [ ] Given 系统为深色，When 首次启动，Then 默认使用深色主题；手动切换后本机持久化。
- [ ] Given 横屏 / 竖屏切换，When 页面重排，Then 不遮挡状态栏、安全区与底部手势条；播放控件不被裁切。
- [ ] Given 系统字体放大，When 浏览主要页面，Then 关键文本不截断到不可读，可滚动区域可访问。
- [ ] Edge case：直播 / 视频全屏时，系统栏显隐与返回手势行为一致且可退出。

**Priority：** Must Have (P0)  
**Effort：** M  
**Dependencies：** 主题 token、响应式断点、系统 UI 控制

---

### Epic B：发现、搜索与详情

#### Must-Have Stories (P0)

##### Story B1：发现页四分类

**User Story：**
```
作为多源用户，
我想要在发现页切换推荐、MV、听书、电台四个分类并分页浏览，
以便不输入关键词也能持续发现内容。
```

**Acceptance Criteria：**

- [ ] Given 打开发现页，When 选择分类，Then 仅加载该分类数据；实现当前分类缓存，来回切换不重复打空请求。
- [ ] Given 分类首屏成功，When 上滑到底，Then 按游标 / 页码续页并去重；无更多时明确停止加载。
- [ ] Given 某分类部分源失败、部分源成功，When 展示列表，Then 成功内容可见，失败原因可查看且不阻塞成功源。
- [ ] Given 全部分类源关闭或不可用，When 进入分类，Then 显示空态与恢复入口（内容源 / 重试）。
- [ ] Edge case：电台卡片区分“直播频率”与“节目专辑 / 主播”，点击分别进入对应播放或详情。

**Priority：** Must Have (P0)  
**Effort：** L  
**Dependencies：** ContentHub、ShelfHub、源能力位

##### Story B2：多范围搜索

**User Story：**
```
作为用户，
我想要在歌曲、听书、电台、MV、视频五个范围搜索，并支持分页加载与结果去重，
以便快速找到某一类内容。
```

**Acceptance Criteria：**

- [ ] Given 搜索范围选中“歌曲”，When 提交关键词，Then 仅查询启用且具备音频能力的源并跨源合并。
- [ ] Given 选择“听书 / 电台 / MV / 视频”，When 搜索，Then 按对应源能力路由，范围互斥且重启后无需记忆。
- [ ] Given 结果超过一页，When 上滑加载更多，Then 请求下一页且不重复追加同一条目；到底后停止。
- [ ] Given 搜索范围无可用源，When 提交关键词，Then 明确提示是源未开启还是源不支持，不显示假空结果。
- [ ] Edge case：综合搜索里的歌手 / 专辑卡片可进入专辑详情与音乐人页；输入法搜索键可触发搜索。

**Priority：** Must Have (P0)  
**Effort：** L  
**Dependencies：** 搜索控制器、ContentHub、源能力位

##### Story B3：专辑、音乐人、作者 / 主播详情

**User Story：**
```
作为用户，
我想要从搜索结果或卡片进入专辑、音乐人、UP 主 / 主播主页并继续播放、分页浏览其作品，
以便沿着内容关系深入消费。
```

**Acceptance Criteria：**

- [ ] Given 点击专辑 / 频道卡片，When 详情返回成功，Then 展示封面、元数据、曲目列表，并支持播放全部、随机播放、单曲播放与收藏。
- [ ] Given 音乐人页加载成功，When 查看热门歌曲与专辑，Then 可点击播放或进入专辑；部分字段缺失时不崩溃。
- [ ] Given UP 主 / 主播主页，When 上滑到末尾，Then 按游标继续加载作品；风控 / 登录失败给出可重试原因。
- [ ] Edge case：返回键 / 手势关闭详情后回到原搜索结果位置，不重新发起整页搜索。

**Priority：** Must Have (P0)  
**Effort：** L  
**Dependencies：** AuthorHub、详情缓存、源详情接口

---

### Epic C：音频播放与本地内容

#### Must-Have Stories (P0)

##### Story C1：音乐队列与全屏播放

**User Story：**
```
作为听众，
我想要播放单曲、专辑或歌单，控制暂停 / 切歌 / 进度 / 顺序 / 单曲循环 / 随机，并在全屏播放页查看封面与歌词，
以便完成日常听歌流程。
```

**Acceptance Criteria：**

- [ ] Given 从任意列表点播，When 播放开始，Then 当前条目、队列来源（专辑 / 歌单 / 历史）与播放状态同步到迷你条与全屏页。
- [ ] Given 用户暂停、拖动进度、切换上一首 / 下一首，When 操作完成，Then 播放器状态与实际音频一致；拖动经过防抖，不产生卡顿。
- [ ] Given 歌词可用，When 播放推进，Then 当前行高亮并随进度滚动；有译文时原文主行、译文次行展示；无歌词显示明确空态。
- [ ] Given 用户切换循环模式，When 播放到末尾，Then 按顺序 / 单曲 / 随机正确推进；队列结束行为可预期。
- [ ] Edge case：曲目 VIP / 版权 / 取流失败时，提示具体类别并提供“换源找同款 / 重试”等可用动作，不无限转圈。

**Priority：** Must Have (P0)  
**Effort：** XL  
**Dependencies：** 音频播放引擎、PlaybackHub、歌词解析、封面取色

##### Story C2：音质选择与降级

**User Story：**
```
作为对音质有要求的用户，
我想要选择可用音质档位，并在该档不可得时自动降级且如实显示实际档位，
以便知道正在听的到底是什么质量。
```

**Acceptance Criteria：**

- [ ] Given 当前源支持多档，When 打开音质选择，Then 展示该源实际支持的档位与当前档；不可用档不可选或标明原因。
- [ ] Given 用户选择较高档但源只返回较低档，When 播放开始，Then 显示实际取得的档位而不是请求档位。
- [ ] Given 切换音质失败，When 恢复播放，Then 保持原播放不中断或给出明确失败提示与重试入口。
- [ ] Edge case：本地文件无音质档位，切换音质只更新偏好、不重载当前本地曲目。

**Priority：** Must Have (P0)  
**Effort：** M  
**Dependencies：** 源音质能力、播放器重载策略

##### Story C3：播放队列、历史、收藏与歌单

**User Story：**
```
作为用户，
我想要管理播放队列、查看最近播放、收藏歌曲并创建 / 编辑本机歌单，
以便反复消费喜欢的内容。
```

**Acceptance Criteria：**

- [ ] Given 队列中存在多首，When 点播队列内条目，Then 立即跳到该条并保持队列顺序。
- [ ] Given 播放一首新歌，When 写入历史，Then 最近播放按时间倒序展示、支持去重与清空；不把搜索 / 收藏数据一并清掉。
- [ ] Given 收藏 / 取消收藏，When 返回列表或播放页，Then 收藏态即时同步并持久化；重启后保留。
- [ ] Given 创建 / 编辑 / 删除本机歌单，When 操作成功，Then 歌单与曲目持久化；支持从列表添加歌曲与播放歌单。
- [ ] Edge case：旧版收藏 / 歌单导入不在首版承诺范围内，但本机数据损坏时需能恢复为空集合而非启动失败。

**Priority：** Must Have (P0)  
**Effort：** L  
**Dependencies：** 本地数据库、收藏 / 历史服务

##### Story C4：后台播放、系统媒体控制与定时关闭

**User Story：**
```
作为通勤 / 睡前用户，
我想要在切后台或锁屏后继续播放音频，在系统媒体通知 / 控制中心操作播放，并可设置定时关闭，
以便不必保持应用前台。
```

**Acceptance Criteria：**

- [ ] Given 正在播放音频，When 应用切到后台或锁屏，Then 音频继续（受系统与音频焦点策略约束），通知 / 控制中心显示标题、封面与播放控制。
- [ ] Given 系统媒体控制触发暂停 / 播放 / 上一首 / 下一首，When 操作到达应用，Then 播放状态同步，不出现双份通知或双播放器。
- [ ] Given 设置 15 / 30 / 60 分钟定时关闭，When 倒计时结束，Then 暂停播放并保留进度；重新播放时可重新设置。
- [ ] Given 来电 / 其他应用抢占音频焦点，When 焦点丢失，Then 按系统规范暂停或降低音量，焦点恢复后行为可预期。
- [ ] Edge case：平台后台能力受限或系统杀死进程时，重新打开应用能恢复上次播放记录与进度（不保证无缝续播）。

**Priority：** Must Have (P0)  
**Effort：** L  
**Dependencies：** just_audio / audio_service 与平台后台配置

##### Story C5：本地音乐

**User Story：**
```
作为用户，
我想要授权访问本机音频文件并在应用内浏览、搜索与播放，
以便把本地曲库与在线内容放在同一个播放器里。
```

**Acceptance Criteria：**

- [ ] Given 首次进入本地音乐，When 未授权，Then 说明用途并请求系统权限；拒绝后显示可重新授权入口。
- [ ] Given 已授权，When 扫描完成，Then 列出本地音频（标题、歌手、专辑、时长、封面可用时），支持搜索 / 排序 / 播放。
- [ ] Given 本地文件被移除或格式不支持，When 尝试播放，Then 跳过并提示具体文件失败，不阻塞其他曲目。
- [ ] Edge case：Android 分区存储 / iOS 文件访问 / OpenHarmony 媒体权限分别使用对应平台适配。

**Priority：** Must Have (P0)  
**Effort：** M  
**Dependencies：** 平台文件 / 媒体库适配、音频引擎

---

### Epic D：视频、MV 与社交层

#### Must-Have Stories (P0)

##### Story D1：视频流上下滑浏览

**User Story：**
```
作为视频用户，
我想要在视频栏上下滑动浏览推荐流，按页加载更多，并且只有当前可见条目播放，
以便像刷短视频一样消费内容而不浪费流量。
```

**Acceptance Criteria：**

- [ ] Given 进入视频栏，When 首屏加载完成，Then 仅当前可见条目请求取流并自动播放；其他条目保持封面 / 占位。
- [ ] Given 上滑切到下一条，When 新条目不可用 / 取流失败，Then 显示分类原因与重试按钮，可继续下滑到下一条。
- [ ] Given 滑到提前加载阈值，When 还有下一页，Then 请求下一页并去重合并；到底后不重复请求。
- [ ] Given 切到其他 tab、打开全屏 / 覆盖层或应用退到后台，When 视频流不再活跃，Then 当前播放暂停或释放，不后台偷跑声音。
- [ ] Edge case：弱网 / 风控时首屏失败可重试；列表内容不会因一条失败整体清空。

**Priority：** Must Have (P0)  
**Effort：** XL  
**Dependencies：** 视频源适配、视频引擎、可见性门控

##### Story D2：MV / 全屏视频播放

**User Story：**
```
作为用户，
我想要在全屏页控制播放、进度、倍速、画质、分 P、线路节点与画面缩放，并阅读弹幕与评论，
以便获得完整的观看体验。
```

**Acceptance Criteria：**

- [ ] Given 打开一条可播放 MV，When 起播成功，Then 展示画面、进度、时间、播放 / 暂停、倍速、自动连播、弹幕开关与设置入口。
- [ ] Given 源提供多画质 / 多线路节点，When 切换，Then 尽量保持位置重新起播；失败时保留原可播线路并提示。
- [ ] Given 视频有多分 P，When 切换分 P，Then 更新当前分 P、标题、进度与弹幕 / 评论归属，不串用上一条数据。
- [ ] Given 播放到结尾或定时关闭，When 触发设置行为，Then 按“自动连播 / 播完暂停 / 定时关闭”执行。
- [ ] Given 视频以 DASH 双轨或其他平台引擎不支持的格式提供，When 当前平台无法合流，Then 按能力降级为可用清晰度或说明不支持，不黑屏无提示。
- [ ] Edge case：双击 / 点按暂停、横拖 seek、亮度 / 音量手势不互相误触；直播流不启用 seek。

**Priority：** Must Have (P0)  
**Effort：** XL  
**Dependencies：** 视频播放后端、DASH / HLS / FLV 能力矩阵、源取流

##### Story D3：视频弹幕与评论

**User Story：**
```
作为视频用户，
我想要观看弹幕、打开评论面板、加载更多评论、展开子回复，并在源支持时点赞 / 评论 / 回复，
以便参与内容讨论。
```

**Acceptance Criteria：**

- [ ] Given 视频有弹幕数据，When 播放进入弹幕时间窗，Then 按轨道 / 时间窗渲染，支持开关、不透明度、显示区域、字号与速度；关闭后不再渲染。
- [ ] Given 打开评论面板，When 首屏加载成功，Then 显示评论总数（若接口提供）、列表与更多按钮；失败显示原因与重试。
- [ ] Given 展开子回复，When 加载完成，Then 仅追加对应 root 的回复；加载中不重复请求。
- [ ] Given 源声明可写评论，When 发送 / 回复 / 点赞，Then 按源能力执行并显示具体成功或失败原因；源不可写时隐藏输入入口。
- [ ] Edge case：切换视频时清空上一条弹幕与评论并标记归属 id，防止串数据；发评论需要登录态时引导登录。

**Priority：** Must Have (P0)（读） / Should Have (P1)（写）  
**Effort：** XL  
**Dependencies：** 视频源社交能力位、表情资源、评论分页

---

### Epic E：直播

#### Must-Have Stories (P0)

##### Story E1：直播推荐、搜索、分区与关注

**User Story：**
```
作为直播用户，
我想要在直播栏浏览推荐、按关键词搜索、按分区筛选与排序，并管理本地关注列表，
以便快速找到想看的直播间。
```

**Acceptance Criteria：**

- [ ] Given 进入直播栏，When 多源推荐混合加载，Then 显示直播间卡片与来源标识，失败源被收敛，不阻塞其他源。
- [ ] Given 选择支持搜索 / 分区的源，When 搜索或选择一级 / 二级分区、排序，Then 返回对应结果；不支持的源不显示假入口。
- [ ] Given 关注 / 取消关注，When 本地关注表更新，Then 重启后保留；源支持站点侧关注时同步，失败不回滚本地表但提示同步失败。
- [ ] Given 支持批量状态的源，When 前台轮询关注房间，Then 按源批量查询开播状态；前台可提示开播，后台不强求推送。
- [ ] Edge case：切换直播主力源后，分区树与筛选重置并重新加载，不拿旧源分区 id 请求新源。

**Priority：** Must Have (P0)  
**Effort：** L  
**Dependencies：** LiveHub、直播源能力位、本地关注存储

##### Story E2：直播间播放与网页兜底

**User Story：**
```
作为直播用户，
我想要在直播间原生播放直播流、切换画质、全屏 / 小窗（平台支持时），取不到直链时自动回退到站方网页，
以便总有方式看到直播内容。
```

**Acceptance Criteria：**

- [ ] Given 源返回可播 HLS / FLV 地址，When 进入直播间，Then 原生起播；支持画质切换与错误重试。
- [ ] Given 源无法返回可播地址，When 打开直播间，Then 显示站方网页兜底（若源提供网页地址）；网页加载失败可重试或返回。
- [ ] Given 房间未开播 / 已下播 / 轮播，When 进入直播间，Then 显示对应中场状态与“再查一次 / 重试”，不黑屏。
- [ ] Given 平台支持系统画中画，When 用户手动进入小窗或开启自动小窗后按 Home，Then 直播继续播放；离开直播间释放资源。
- [ ] Given 语音直播 / 聊天室形态，When 无视频流，Then 使用对应占位 / 语音舞台展示，不强行挂视频控件。
- [ ] Edge case：全屏切换、横竖屏、弹幕输入条出现时控件不重叠，横屏控件布局可用。

**Priority：** Must Have (P0)  
**Effort：** XL  
**Dependencies：** 直播播放后端、WebView 兜底、PiP 适配

##### Story E3：直播弹幕与平台表情

**User Story：**
```
作为直播用户，
我想要在支持的直播间收 / 发弹幕、查看历史弹幕并使用平台图片表情，
以便参与直播互动。
```

**Acceptance Criteria：**

- [ ] Given 当前源声明可收弹幕，When 进入直播间，Then 连接弹幕流并渲染消息；断线按退避重连，失败安静结束不破坏播放。
- [ ] Given 当前源声明可发弹幕，When 输入并发送，Then 遵守源字数上限（按 Unicode 码位）并回显具体成功 / 失败原因；不可发时不显示输入条。
- [ ] Given 平台提供图片表情，When 打开表情面板，Then 加载房间表情图片；发送整条表情按源协议处理；加载失败退回可用文本方式或明确空态。
- [ ] Edge case：退出直播间取消订阅并关闭连接；历史弹幕与实时弹幕不重复。

**Priority：** Should Have (P1)  
**Effort：** XL  
**Dependencies：** 平台弹幕协议适配、WebSocket / WebView 桥、表情资源缓存

---

### Epic F：内容源、登录态与协议能力

#### Must-Have Stories (P0)

##### Story F1：内容源管理与主力源

**User Story：**
```
作为高级用户，
我想要查看、搜索、开关内容源，为音乐 / 视频 / MV / 听书 / 电台 / 直播选择主力源，并单个或批量测试源可用性，
以便控制每次搜索与发现优先走哪些来源。
```

**Acceptance Criteria：**

- [ ] Given 打开内容源页，When 查看列表，Then 按类别 / 分组展示源名、状态、能力与开关；支持搜索与“只看已开启”。
- [ ] Given 关闭某个源，When 返回搜索 / 发现 / 视频 / 直播，Then 该源不再参与对应请求；重新开启后恢复。
- [ ] Given 选择某类主力源，When 执行搜索 / 发现，Then 优先使用该源；主力源被关闭或删除时按优先级回退，不让该类整块失效。
- [ ] Given 点击“试一下”或批量测试，When 探测完成，Then 显示成功 / 失败原因与耗时；批量测试不因单源超时拖垮整批。
- [ ] Edge case：直播主力源槽位与点播源槽位独立；同一 id 的源开关在直播 / 视频 / 音乐间共用。

**Priority：** Must Have (P0)  
**Effort：** L  
**Dependencies：** SourceRegistry、SourceToggle、PrimarySource

##### Story F2：声明式源与脚本源

**User Story：**
```
作为源配置作者，
我想要通过 JSON 配置或受控脚本描述源站的搜索、专辑、取流、歌词、详情与直播列表能力，并在导入后立即生效，
以便新增源不需要改界面或重新发版。
```

**Acceptance Criteria：**

- [ ] Given 导入一份合法 JSON 源配置，When 校验通过，Then 注册为可用源并可被搜索 / 取流调用；语法或签名自检失败时指出字段错误且不覆盖原配置。
- [ ] Given 声明式源支持 `json` / `regex` / `dom` 取数、字段加工管道、变量与模板、`tiers` 降级、`song` / `album` / `artist` / `live` 能力，When 调用对应功能，Then 行为与源配置声明一致。
- [ ] Given 源配置需要请求签名（如 MD5 / SHA1 / SHA256 参数签名或白名单算法），When 执行请求，Then 按配置计算签名；未提供自检样例或自检失败的配置不可启用。
- [ ] Given 源需要页面上下文取数 / 现签，When 当前平台具备 WebView 能力，Then 通过脚本通道在站点页面执行并回传结构化结果；平台不具备时标记能力不可用并降级，不阻塞应用。
- [ ] Given 导入 / 移除用户源配置，When 重启应用，Then 用户配置与出厂配置状态正确恢复；支持恢复出厂源。
- [ ] Edge case：脚本源只允许受控入口与白名单域名，拒绝任意文件系统或宿主能力访问；脚本异常带来源 id 记录，不导致应用崩溃。

**Priority：** Must Have (P0)  
**Effort：** XL  
**Dependencies：** 声明式引擎、脚本桥、JS 运行时 / WebView

##### Story F3：登录、登录态体检与导出导入

**User Story：**
```
作为需要登录后内容的用户，
我想要在应用内 WebView 登录站点、查看源登录态是否有效、导入 / 导出登录态文件，
以便访问需要账号的源、歌单与评论能力。
```

**Acceptance Criteria：**

- [ ] Given 打开支持登录的源，When 进入登录页并完成登录，Then 登录 Cookie / Token 按域保存到本机，并可被对应源请求使用。
- [ ] Given 执行登录态体检，When 请求成功且返回登录特征，Then 显示已登录；失效 / 被风控 / 网络失败明确区分，不能把网络失败显示成未登录。
- [ ] Given 导出登录态，When 用户主动确认，Then 输出约定格式文件并提示敏感风险；日志、界面快照与错误信息不包含 Cookie / Token 明文。
- [ ] Given 导入登录态，When 格式正确，Then 校验并合并到对应域；格式错误给出可操作提示，不破坏现有登录态。
- [ ] Edge case：iOS / OpenHarmony 对 WebView 与 Cookie 存储有平台差异，能力不可用时隐藏导入 / 登录入口并说明原因。

**Priority：** Must Have (P0)  
**Effort：** L  
**Dependencies：** WebView 适配、Cookie 存储、导入导出文件选择器

##### Story F4：核心手写源与直播源覆盖

**User Story：**
```
作为普通用户，
我想要网易云、B 站、抖音、懒人听书等手写源以及 B 站 / 虎牙 / 斗鱼 / 抖音直播源在 Android 上保持可用，
以便常用内容来源不因重写缺失。
```

**Acceptance Criteria：**

- [ ] Given 启用手写音乐源，When 搜索 / 取流 / 歌词 / 专辑 / 音乐人，Then 通过对应源实现工作；接口失败返回分类错误。
- [ ] Given 启用 B 站 / 抖音视频源，When 视频流 / MV 搜索 / 取流 / 弹幕 / 评论，Then 返回统一领域模型，界面不识别源类名。
- [ ] Given 启用 B 站 / 虎牙 / 斗鱼 / 抖音直播源，When 推荐 / 搜索 / 分区 / 取流 / 弹幕（按源能力），Then 能力位与实现一致；不支持的入口不显示。
- [ ] Given 站点改版或接口失效，When 解析失败，Then 记录可定位日志并返回 `SourceIssue`，不吞异常当空结果。
- [ ] Edge case：网易云 eapi、B 站 WBI / DASH、抖音页面现签、虎牙 / 斗鱼弹幕等平台特异协议保持独立适配器，不泄漏到 UI 或通用中间层。

**Priority：** Must Have (P0)  
**Effort：** XL  
**Dependencies：** 手写源移植 / 重写、协议签名实现、WebView 现签

---

### Epic G：设置、缓存、日志与更新

#### Must-Have Stories (P0)

##### Story G1：网络节奏与内容源设置

**User Story：**
```
作为遇到风控或网络较差的用户，
我想要调整全局并发、同域请求间隔与 B 站接口间隔，并立即生效，
以便在速度与稳定性之间取舍。
```

**Acceptance Criteria：**

- [ ] Given 设置页打开网络节奏，When 拖动滑杆，Then 数值落入约定范围（并发 16–96 默认 48、同域间隔 30–500ms 默认 80、B 站间隔 60–1000ms 默认 240）并立即应用、持久化。
- [ ] Given 并发被调低，When 新请求进入，Then 网关遵守新上限；正在进行的请求不被强制中断。
- [ ] Given 同域请求频繁触发 403 / 412 / 418 / 429，When 进入冷却，Then 冷却按 host + 接口族记录并自动退避，不因单次失败锁死同域其他接口。
- [ ] Edge case：非法输入 / 越界值恢复默认值；不因写入偏好失败导致设置页崩溃。

**Priority：** Must Have (P0)  
**Effort：** M  
**Dependencies：** 网络网关、设置存储

##### Story G2：视频播放设置

**User Story：**
```
作为视频用户，
我想要配置后台音频、自动连播、播完暂停、自动旋转、直播 / 全屏自动小窗、定时关闭、画面缩放、默认倍速与记住上次画质，
以便按自己的习惯观看。
```

**Acceptance Criteria：**

- [ ] Given 设置页视频播放区域，When 修改任一项，Then 立即写入本机偏好并在下次进入播放页生效。
- [ ] Given 开启“后台音频”，When 全屏视频切后台或熄屏，Then 音频继续；关闭后切后台暂停。
- [ ] Given 开启“记住上次画质”，When 再次进入同源视频，Then 使用上次档位；关闭则从源默认最高可用档开始。
- [ ] Given 平台不支持系统小窗，When 用户查看设置，Then 条目说明不可用原因或不显示开关，不提供无效入口。
- [ ] Edge case：设置项只影响全局默认行为，单条视频的临时调整（如当前倍速、视窗缩放）不污染全局设置，除非用户明确选择记住。

**Priority：** Must Have (P0)  
**Effort：** M  
**Dependencies：** 偏好存储、播放器设置接线、平台能力位

##### Story G3：缓存管理、日志、关于与更新

**User Story：**
```
作为用户，
我想要查看并清理缓存、查看运行日志、清空播放历史、查看版本与开源许可信息，并检查更新，
以便控制本机占用与排查问题。
```

**Acceptance Criteria：**

- [ ] Given 缓存管理页，When 查看，Then 按类别显示封面 / 图片 / 接口缓存 / 临时文件等占用；可分类或全部清理，清理后不影响登录态与收藏。
- [ ] Given 运行日志页，When 打开，Then 显示最近日志（环形缓冲，至少 5000 条），可按级别过滤；日志不含 Cookie / Token / 敏感查询参数。
- [ ] Given 清空播放历史，When 用户确认，Then 仅清空历史，不影响收藏、歌单与搜索历史（按既有口径）。
- [ ] Given 关于页，When 查看，Then 显示版本、构建信息、开源许可与免责声明；检查更新仅在用户触发时请求可信地址并提示结果，不静默安装。
- [ ] Edge case：离线或更新源不可达时给出网络错误提示，不阻塞应用启动与播放。

**Priority：** Must Have (P0)  
**Effort：** M  
**Dependencies：** 缓存目录管理、日志服务、版本信息、更新检查服务

---

### Should-Have Stories (P1)

##### Story H1：系统画中画与跨端视频后台策略

**User Story：**
```
作为视频 / 直播用户，
我想要在支持的平台使用系统画中画继续观看，并清楚哪些页面支持小窗，
以便切到其他应用时不中断。
```

**Acceptance Criteria：**

- [ ] 视频流页不进小窗，只做后台音频；直播与 MV / 全屏页在平台支持时支持手动 / 自动小窗。
- [ ] 小窗中隐藏完整播放页覆盖层，退出小窗回到原页面时进度与状态保持。
- [ ] iOS / OpenHarmony 能力以平台实现与真机验证为准；未验证前不显示自动小窗开关为“已启用”。

**Priority：** Should Have (P1)  
**Effort：** L  
**Dependencies：** PiP 平台适配、平台验证

##### Story H2：OpenHarmony / iOS 适配与能力降级

**User Story：**
```
作为 iPhone 或鸿蒙用户，
我想要使用核心的发现、搜索、播放、来源管理与本地偏好功能，并看到与平台能力匹配的入口，
以便在不支持的平台上不被假功能误导。
```

**Acceptance Criteria：**

- [ ] 同一 Dart 业务代码在 Android / iOS / OpenHarmony 构建；平台差异通过适配器与能力位表达。
- [ ] Android / iOS 的 P0 核心流程通过真机验收；OpenHarmony 至少通过核心浏览、搜索、音频播放、本地偏好与源管理验收，特定高级能力可延后。
- [ ] 能力不可用时不显示按钮或标注“当前平台暂不支持”，不出现点击无响应。
- [ ] 版本升级策略：三端锁定经验证的 Flutter 基线；OHOS 适配版本按季度评估升级，不单独改业务语义。

**Priority：** Should Have (P1)  
**Effort：** XL  
**Dependencies：** 平台插件适配、设备与构建环境

##### Story H3：导入 / 导出源配置与登录态批量管理

**User Story：**
```
作为高级用户，
我想要导入 / 导出内容源配置、批量检查登录态，并在源更新后快速替换配置，
以便维护多来源环境。
```

**Acceptance Criteria：**

- [ ] 支持从文件导入 JSON / JS 源配置与登录态 JSON，导入前校验格式与版本。
- [ ] 导出内容明确标注敏感信息，输出路径由用户选择；不自动上传。
- [ ] 可移除用户导入源并恢复出厂配置。

**Priority：** Should Have (P1)  
**Effort：** M  
**Dependencies：** 文件选择 / 分享适配、源配置管理

##### Story H4：无障碍与多设备适配

**User Story：**
```
作为使用大字体、读屏或平板 / 横屏的用户，
我想要主要流程可读、可操作，并在不同屏幕尺寸下合理布局，
以便不因设备差异被排除。
```

**Acceptance Criteria：**

- [ ] 主要交互控件语义标签完整（播放 / 暂停 / 进度 / 静音 / 返回等），图标按钮具备语义。
- [ ] 文本与背景对比度满足 WCAG AA（正文 ≥ 4.5:1，大字 ≥ 3:1）；主题 token 统一管理，禁止散落硬编码色值。
- [ ] 平板 / 横屏下关键页面不出现不可达按钮或重叠文本；测试至少覆盖手机竖屏与横屏。

**Priority：** Should Have (P1)  
**Effort：** M  
**Dependencies：** 设计 token、响应式组件、语义测试

---

### Nice-to-Have Stories (P2)

##### Story I1：桌面端适配评估

**User Story：**
```
作为桌面用户，
我想要在 macOS / Windows / Linux 使用核心浏览与播放能力，
以便在大屏上继续消费内容。
```

**Acceptance Criteria：**

- [ ] 仅在移动三端稳定后评估；输出可行性结论与适配范围，不预先承诺交付时间。
- [ ] 不因桌面适配破坏移动端目录与依赖边界。

**Priority：** Nice to Have (P2)  
**Effort：** XL  
**Dependencies：** 桌面端播放 / WebView / 平台适配评估

##### Story I2：旧版数据导入

**User Story：**
```
作为从旧版 Android 升级的用户，
我想要按需导入旧版收藏、历史、歌单与登录态，
以便不丢失累积数据。
```

**Acceptance Criteria：**

- [ ] 以独立导入工具 / 流程评估，不把旧 SharedPreferences 结构带入新架构；导入前备份原数据。
- [ ] 仅导入可验证格式，失败不破坏新库数据。

**Priority：** Nice to Have (P2)  
**Effort：** L  
**Dependencies：** 旧版数据格式说明、迁移工具

##### Story I3：更多内容源与平台增强

**User Story：**
```
作为用户，
我想要后续持续接入更多来源与播放增强能力，
以便扩展内容覆盖。
```

**Acceptance Criteria：**

- [ ] 新增源通过声明式配置或适配器接入，不改 UI；每新增源补充离线解析测试与来源说明。
- [ ] 新增强能力必须同步更新能力位、平台矩阵与失败提示，不允许假能力位。

**Priority：** Nice to Have (P2)  
**Effort：** 按项评估  
**Dependencies：** 架构稳定性

---

### Functional Requirements

| Req ID | Description | Priority | Status |
|---|---|---|---|
| FR-001 | 五栏主框架：发现 / 音乐 / 我的 / 视频 / 直播；全局迷你播放条 | P0 | Open |
| FR-002 | 深色 / 浅色主题切换与持久化；系统栏 / 安全区适配 | P0 | Open |
| FR-003 | 发现页推荐 / MV / 听书 / 电台四分类，支持分页、缓存与失败收敛 | P0 | Open |
| FR-004 | 搜索五种范围（歌曲 / 听书 / 电台 / MV / 视频），范围互斥，支持分页 | P0 | Open |
| FR-005 | 专辑 / 频道 / 主播 / 音乐人 / UP 主详情页与分页 | P0 | Open |
| FR-006 | 音乐播放队列、播放模式、进度拖动、上一首 / 下一首 | P0 | Open |
| FR-007 | 歌词解析与同步、双语歌词、歌词空态 | P0 | Open |
| FR-008 | 音质档位展示、选择、自动降级与实际档位反馈 | P0 | Open |
| FR-009 | 后台音频播放、系统媒体控制、音频焦点、定时关闭 | P0 | Open |
| FR-010 | 收藏、最近播放、历史、本机歌单创建 / 编辑 / 删除 | P0 | Open |
| FR-011 | 本地音乐权限、扫描、搜索、播放 | P0 | Open |
| FR-012 | 视频流上下滑浏览、预加载、可见性播放门控 | P0 | Open |
| FR-013 | MV / 全屏视频：播放、进度、倍速、画质、分 P、线路节点、画面缩放 | P0 | Open |
| FR-014 | 视频弹幕渲染与弹幕设置（开关 / 不透明度 / 区域 / 字号 / 速度） | P0 | Open |
| FR-015 | 视频评论列表、分页游标、子回复展开、失败重试 | P0 | Open |
| FR-016 | 视频评论点赞 / 发评 / 回复（仅在源声明可写时展示） | P1 | Open |
| FR-017 | 视频自动连播 / 播完暂停 / 后台音频设置 | P0 | Open |
| FR-018 | 视频 / 直播系统画中画（平台支持时） | P1 | Open |
| FR-019 | 直播推荐混排、搜索、分区树、排序、本页来源概览 | P0 | Open |
| FR-020 | 直播关注本地表、站点关注（支持时）、开播批量状态轮询 | P0 | Open |
| FR-021 | 直播间原生播放（HLS / FLV）、画质切换、网页兜底、未开播状态 | P0 | Open |
| FR-022 | 直播弹幕历史 / 实时接收、发送、平台图片表情（按源能力） | P1 | Open |
| FR-023 | 内容源列表、搜索筛选、开关、单源 / 批量探测 | P0 | Open |
| FR-024 | 六类主力源槽位（音乐 / 视频 / MV / 听书 / 电台 / 直播）与回退 | P0 | Open |
| FR-025 | 声明式源引擎：JSON / regex / DOM、字段管道、变量模板、签名、tiers、album / artist / live | P0 | Open |
| FR-026 | 脚本源：站点页面上下文执行、分片回传、受控桥接 | P0 | Open |
| FR-027 | 手写源适配器：网易云、B 站、抖音、懒人听书及四直播源 | P0 | Open |
| FR-028 | WebView 登录、登录态存储、体检、导入 / 导出 | P0 | Open |
| FR-029 | 源配置导入 / 导出 / 恢复出厂 | P1 | Open |
| FR-030 | 设置：网络节奏（并发、同域间隔、B 站间隔）立即生效 | P0 | Open |
| FR-031 | 设置：视频播放项（后台、连播、暂停、旋转、小窗、定时、缩放、倍速、记住画质） | P0 | Open |
| FR-032 | 缓存分类统计与清理；播放历史清空 | P0 | Open |
| FR-033 | 运行日志（≥5000 条环形缓冲，脱敏）与关于 / 许可 / 更新检查 | P0 | Open |
| FR-034 | 三端能力位与平台降级，未支持能力不展示假入口 | P0 | Open |
| FR-035 | 数据本地化存储与版本迁移；源配置 / 登录态文件与业务库分离 | P0 | Open |
| FR-036 | 错误分层：网络 / 风控 / 登录 / 版权 / 解析 / 不支持，用户可操作 | P0 | Open |
| FR-037 | 源请求网关：全局并发、同域间隔、分族冷却、重试、取消、Cookie 隔离 | P0 | Open |
| FR-038 | 视图与源解耦：界面不 import 具体源类，新增源不改页面 | P0 | Open |
| FR-039 | 自动更新检查（用户触发、可信渠道、不静默安装） | P1 | Open |
| FR-040 | 无障碍语义、对比度、字体缩放与横屏适配 | P1 | Open |

### Non-Functional Requirements

| Req ID | Category | Description | Target |
|---|---|---|---|
| NFR-001 | Performance | 冷启动到首帧（参考中端设备，非首次安装） | ≤ 2.5s（验收目标，待基线测量） |
| NFR-002 | Performance | 暖启动到可交互 | ≤ 1.0s |
| NFR-003 | Performance | 列表滚动流畅度 | 常规列表不持续掉帧；关键路径 jank 率 < 5%（profile 模式测量） |
| NFR-004 | Performance | 搜索 / 发现页加载反馈 | 用户操作后 100ms 内出现加载态；首屏结果目标 ≤ 3s（网络正常） |
| NFR-005 | Reliability | 核心功能崩溃率 | 自动化 / 设备验收无阻断级崩溃；P0 流程无必现崩溃 |
| NFR-006 | Reliability | 源失败隔离 | 单源失败不导致搜索 / 发现 / 直播整页失败；失败可重试 |
| NFR-007 | Maintainability | 静态分析 | `flutter analyze` 0 error / 0 warning（项目规则内） |
| NFR-008 | Maintainability | 核心逻辑测试 | 源解析、分页、播放状态、网络网关、存储迁移具备单元测试；核心模块覆盖率目标 ≥ 70%（不追求全仓数字） |
| NFR-009 | Security | 凭据与隐私 | 不在仓库 / 日志 / 崩溃信息中出现 Cookie、Token、密码或个人路径；敏感存储使用平台安全存储 |
| NFR-010 | Security | 传输安全 | 默认 TLS 校验开启；不允许为单个源全局关闭证书校验；明文 HTTP 仅按域名白名单与平台配置例外处理 |
| NFR-011 | Security | WebView 边界 | 仅允许受信域名使用 JS 桥；禁用任意文件访问；外部 scheme 拦截并提示 |
| NFR-012 | Compatibility | 平台基线 | Android 24+、iOS 15+（跟随选定 Flutter 基线的官方支持范围）；OpenHarmony 以社区稳定适配线与目标 API 验证为准 |
| NFR-013 | Accessibility | 可访问性 | 正文对比度 ≥ 4.5:1，控件具备语义标签，支持系统字体缩放不破坏主流程 |
| NFR-014 | Localization | 语言 | 首版简体中文；文案集中管理，为后续国际化留结构，不硬编码在多个页面 |
| NFR-015 | Privacy | 数据最小化 | 无自有账号体系；默认不接入第三方统计 / 广告 SDK；本机数据可由用户清理，导出需明确确认 |

---

## Success Metrics

### Key Performance Indicators (KPIs)

#### Primary Metric (North Star)

**Metric：** 0.28.1 范围内 P0 / P1 功能在 Android 主平台的验收通过率  
**Definition：** [Flutter 迁移基线清单](Flutter迁移基线清单.md) 中标记为“保留且 P0/P1”的条目，按对应验收要点逐项执行设备 / 自动化验收，通过条目数 ÷ 适用条目总数。  
**Current Baseline：** 尚无 Flutter 版本（0%）；旧版 0.28.1 为已实现基线。  
**Target：** M4 结束前 Android P0 100%、P1 ≥ 90%；M5 前 Android 全量 P0/P1 100%。  
**Why This Metric：** 重写的第一价值是“能力不倒退”，功能对照通过率是最直接、可核验的衡量方式。

#### Secondary Metrics

| Metric | Current | Target | Timeframe |
|---|---|---|---|
| iOS P0 功能验收通过率 | 0% | 100%（核心流程）；平台受限项有明确降级说明 | M5 |
| OpenHarmony P0 核心验收通过率 | 0% | 发现 / 搜索 / 音频播放 / 偏好 / 源管理 100%；高级能力允许滞后 | M5 |
| `flutter analyze` 问题数 | N/A | 0 error / 0 warning | 每个合并门禁 |
| 核心模块单元测试覆盖（解析 / 中间层 / 网络 / 播放状态 / 存储） | 0 | ≥ 70%（行覆盖率，按选定的核心包统计） | M3 起持续 |
| 崩溃 / 阻断缺陷 | N/A | P0 流程 0 个阻断缺陷 | 每个里程碑 |
| 冷启动 P50（参考设备） | 未测 | ≤ 2.5s | M4 测量 |
| 单源失效影响面 | 旧版存在整页失败风险 | 单源失败不影响其他源成功内容展示 | M2 起持续 |

### Measurement Framework

**Framework Used：** 定制验收矩阵（里程碑门禁 + HEART 的 Happiness / Task success 维度）。

**Acquisition：** 不适用（无自有账号与线上投放）。通过仓库 Release / TestFlight / 应用市场安装统计（平台提供）观察，不接入应用内追踪。

**Activation：** 首次启动到成功播放第一条内容（音频或视频）或进入一个直播间的完成率，通过受控测试用户验收记录统计。

**Retention：** 通过测试用户回访与播放历史留存做定性 / 小样本评估；不默认上报用户行为数据。

**Task success：** 关键任务（搜索并播放、跨源失败换源、切换主力源、登录并体检、直播追关注）在设备验收脚本中的成功率与耗时。

**Reliability：** 单元测试、接口解析回归（可选在线 / 离线 fixture 两套）与设备验收结果。

### Analytics Implementation

**首版不接第三方行为统计 SDK。** 验收数据来源：

- 本地调试日志（脱敏、环形缓冲，用户可导出）；
- 自动化测试与覆盖率报告；
- 设备验收记录表（按迁移基线清单条目填写）；
- 如未来引入遥测，必须单独通过隐私评审、默认关闭或明确告知用户，并禁止上报 Cookie / 搜索词 / 播放内容等敏感数据。

**Events to Track（仅本地调试日志 / 验收记录）：**

- `app_first_frame` — 冷启动首帧完成
- `playback_start` / `playback_fail` — 音频 / 视频起播与失败分类（不含 URL 中的敏感参数）
- `source_probe_result` — 单源探测结果与耗时
- `search_complete` — 搜索范围、结果条数、耗时（不记录关键词明文到持久日志）
- `live_room_enter` — 直播间进入与播放方式（原生 / 网页兜底）

---

## Scope

### In Scope

**Phase 1（M1–M3，MVP / 核心可用）：**

- 工程根基：Flutter 工程、主题、路由、状态管理、网络网关、本地存储、日志与错误分层。
- 源引擎：声明式源核心（JSON / regex / DOM、模板变量、字段管道、签名、tiers、专辑 / 音乐人 / 发现）、源注册与开关、主力源、内容源页、登录 WebView 与登录态体检。
- 音频主链路：歌曲搜索、发现推荐、专辑 / 音乐人、播放队列、歌词、音质、后台播放、收藏 / 历史 / 歌单、本地音乐、设置基础项。
- 手写音乐源优先接入：网易云、B 站、酷我 / QQ / 咪咕 / 酷狗 / 千千等迁移以对照清单为准；懒人听书、蜻蜓、荔枝等听书 / 电台源。
- 基础构建与测试：`flutter analyze`、单元测试、离线 fixture 解析测试、Android 真机冒烟。

**Phase 2（M4–M5，完整对照与跨端）：**

- 视频 / MV：视频流、MV 全屏、分 P、画质 / 节点、弹幕、评论读（写操作视源能力与平台）、设置项、后台音频 / PiP（平台支持）。
- 直播：四源推荐 / 搜索 / 分区 / 关注 / 播放 / 网页兜底 / 弹幕（按源能力）/ 表情 / 开播轮询。
- 脚本源完整通道、源配置导入导出、批量登录态管理。
- iOS 核心功能适配与真机验收；OpenHarmony 核心功能适配与真机验收（允许高级特性滞后）。
- 性能测量、无障碍、稳定性修复与内测发布准备。

### Out of Scope（Explicitly Excluded）

- **不照搬旧实现：** Kotlin/Compose 代码、单快照 `UiState`、旧模块划分与硬编码颜色；仅复用经过验证的协议结论、配置语义与功能口径。
- **不提供内容托管 / 下载 / 离线缓存音视频：** 应用不存储、不分发版权内容；缓存仅限封面、图片、接口元数据与必要临时文件。
- **不做绕过付费 / VIP / DRM / 地区限制：** 源不可用就如实提示；不伪造可播地址或解锁能力。
- **不做假功能入口：** 无接口的点赞 / 收藏 / 投币 / 关注 / 发弹幕 / 字幕等不展示（见迁移基线清单“明确不做”）。
- **首版不做自有后台、账号、云同步、推送服务、广告 SDK、第三方行为统计分析。**
- **首版不做桌面端构建发布、Web 端发布、TV / 车机适配。**
- **不承诺首版自动迁移 `master` 本地数据。**

### Future Considerations

- macOS / Windows / Linux 桌面端适配评估；
- 旧版 Android 本地数据迁移工具；
- 更多可配置源与社区源分享 / 订阅机制（需安全校验）；
- 可选的多语言（英文）与更完整无障碍；
- 源健康巡检与回归测试平台化；
- 若平台生态成熟，统一视频播放后端与更完整的 iOS / OHOS 现签能力。

---

## Technical Considerations

### High-Level Architecture

采用 Flutter 单体模块化（modular monolith）+ 功能域优先的目录组织，严格区分表现层、领域层、数据与源适配层。关键原则：

1. **UI 不识别具体站点：** 页面只消费领域模型、仓库接口、能力位与 `Notice / SourceIssue`，新增源不修改页面。
2. **源实现分层：** 声明式配置（JSON/JS 脚本）优先；平台特异签名、请求体加密、DASH 合流、直播取流 / 弹幕 / 关注 / 批量状态等保留手写适配器。
3. **按域拆分状态：** 用 Riverpod 按功能域维护 `Notifier / AsyncNotifier`，避免旧版 127 字段单快照与跨域 `.copy()`。
4. **播放统一协调：** 音频与视频 / 直播分别有播放后端，但由全局播放协调器裁决所有权、音频焦点、后台与画中画，避免多个播放器同时出声。
5. **平台能力显式化：** 每项平台相关能力通过 `PlatformCapabilities` 与源能力位声明；不支持时隐藏或降级，不允许假入口。
6. **错误可操作：** 网络 / 风控 / 登录 / 版权 / 解析 / 不支持 / 取消分类建模，保留源原话与重试入口，禁止静默吞异常。

详细架构、选型对比、目录结构、跨端可行性与里程碑见 [架构方案](架构方案.md)。

### Technology Stack

**客户端：**

- Flutter / Dart：以同一上游基线对齐 Android / iOS，OpenHarmony 使用 CPF-Flutter 对应稳定适配版本；版本锁定并通过 FVM 或等效手段管理。
- 状态管理：`flutter_riverpod`（按域 Provider / AsyncNotifier，依赖注入复用 ProviderScope）。
- 路由：`go_router`（底部导航 Shell + 全屏播放 / 直播覆盖层 + 深链预留）。
- 网络：`dio` 作为传输层，外包自建请求网关（并发闸、同域间隔、分族冷却、重试、取消、Cookie 隔离、身份池）。
- 存储：简单偏好 `shared_preferences`；结构化本地数据（收藏 / 历史 / 歌单 / 关注 / 播放进度）使用 SQLite 封装（Drift 或等效迁移能力）；敏感登录态使用 `flutter_secure_storage` 或等效安全存储。
- 音频播放：`just_audio` + `audio_service`（Android Media3 / iOS AVPlayer / OpenHarmony 社区适配）。
- 视频 / 直播播放：通过 `PlaybackBackend` 抽象；基础路径采用 `video_player`（Android / iOS 官方、OHOS 适配），Android 高级格式与 DASH 合流 / FLV 采用原生 Media3 适配器；iOS / OpenHarmony 受限格式按能力降级或后续评估替代内核。
- WebView / 脚本源：`webview_flutter`（Android / iOS / OHOS 适配）；如拦截 / 无头需求无法满足再评估 `flutter_inappwebview` 或自研平台插件。
- 解析与工具：`html`（DOM 解析）、`crypto` / 必要加密库、`path_provider`、`file_picker` / `share_plus`（平台适配确认后引入）。

**后端 / 基础设施：**

- 无自有后端；所有内容请求由客户端直接面向第三方站点接口。
- 更新检查可通过仓库 Release 元数据等静态渠道实现，作为可选能力，不引入隐私追踪。
- 构建与 CI：GitHub Actions（或本地等效脚本）运行 `flutter analyze`、单元测试与构建冒烟；iOS / OpenHarmony 构建需对应 macOS / DevEco 环境，CI 条件不足时保留本地门禁脚本与验收记录。

### API Requirements

**自有服务端 API：** 无。

**外部接口：**

- 各内容源站点的搜索、专辑 / 音乐人 / 作者、取流、歌词、评论、弹幕、直播列表 / 分区 / 取流 / 状态接口；由源适配器封装，接口地址与协议参数不得散落 UI / domain。
- 站点登录页面与 Cookie / Token 域；由 WebView 适配器与 Cookie 存储管理。
- 更新版本元数据（可选、可信 HTTPS 地址）。

**统一源契约（示意）：** 面向领域层的仓库接口与源能力接口应覆盖：

- 音乐 / 音频：`search`、`albumCards` / `albumFeed`、`albumDetail`、`artistCards` / `artistDetail`、`resolveStream`、`lyricPair`、`charts` / `chartSongs`、`enrich`。
- 视频：`feed`、`videoSearch`、`parts`、`stream`（含画质 / 音轨 / 请求头 / 节点）、`danmaku`、`comments`、`replies`、`likeComment`、`postComment`、`byBvid`。
- 直播：`recommend`、`search`、`areas`、`areaRooms`、`followed` / `setFollow`、`states`、`play`、`webUrl`、`danmakuFlow`、`sendDanmaku`、`emoticons`。
- 能力位：`canWriteComments`、`canPostImages`、`searchable`、`hasAreas`、`areaSorts`、`nativePlay`、`danmakuSendable`、`danmakuMaxLen` 等，必须与实现一致。

### Security Requirements

- **认证：** 无自有账号；第三方站点登录由平台 WebView 完成，应用不收集用户密码。Cookie / Token 仅保存于本机安全存储，按域名隔离，不写入日志 / 崩溃报告 / 仓库。
- **授权：** 外部文件导入 / 导出、本地音乐权限均由用户主动触发并明确说明用途；拒绝权限后应用仍可用在线功能。
- **加密与传输：** 默认启用系统 TLS 校验；不得全局关闭证书校验。确需明文 HTTP 的媒体域名按平台网络安全配置做最小范围例外并记录理由。
- **WebView 安全：** 限制 JS 桥可调用方法与来源域名；禁止 `file://` 任意访问；拦截未知外部 scheme；清理站点权限请求；隐藏 / 现签页面与可见登录页隔离。
- **限流与合规：** 全局并发与同域间隔可调；遵守站点响应码退避（403 / 412 / 418 / 429 分族冷却）；不实现批量抓取、绕过会员 / 付费 / DRM 或攻击性并发。
- **日志脱敏：** URL 查询参数中的签名 / 令牌、Cookie、Authorization、邮箱 / 手机号等字段脱敏；日志导出前提示用户检查。
- **依赖安全：** 锁定依赖版本（含 OHOS 适配 git tag），升级时审查变更；不引入来源不明的脚本执行能力。

### Performance Requirements

- 参考设备：中端 Android 真机（基线测量后固定型号与系统版本）；iOS 与 OpenHarmony 各自记录参考设备。
- 冷启动首帧 ≤ 2.5s，暖启动 ≤ 1.0s（首次验证后校准）。
- 搜索 / 发现首屏操作反馈 ≤ 100ms 内展示加载态；网络正常时首屏结果目标 ≤ 3s。
- 列表分页去重、图片懒加载 / 缓存、封面尺寸解码；避免在主 isolate 做大规模 JSON / DOM 解析（必要时 `Isolate.run` / `compute`）。
- 播放器切歌 / 切源取消旧请求；离开页面释放订阅、WebView 与播放器资源；禁止后台无主播放。
- 启动阶段不阻塞在非必要源探测、全量缓存扫描或更新检查上。

### Scalability

- 客户端单机运行，无服务端扩容问题；需考虑源数量增长（30+ → 更多）带来的搜索并发与解析复杂度：通过源注册表、能力位、并发闸、超时与失败隔离控制。
- 用户数据量增长（历史 / 缓存 / 日志）通过分页查询、索引、环形日志与定期清理控制。
- 未来桌面端 / 新源类型通过新增适配器与路由模块扩展，不修改既有页面。

### Data Considerations

**Data Model（领域主模型）：**

- 内容：`Song`、`AlbumHit / AlbumDetail`、`ArtistHit / ArtistDetail`、`Shelf`、`MvItem`、`VideoPart`、`MvStream`、`LiveRoom`、`LiveArea`、`LivePlay`、`LiveState`、`DanmakuCue`、`VideoComment`、`LyricLine`、`Notice`。
- 源：`SourceSpec`、`SourceSlot`（音乐 / 视频 / MV / 听书 / 电台 / 直播）、源能力位、`SourceIssue`。
- 用户数据：收藏、歌单、播放历史、视频进度、直播关注、搜索历史、偏好设置、登录态（按源 / 域）、导入的源配置、运行日志。

**Storage Requirements：**

- 结构化数据存本机 SQLite（或等效持久层），需要 schema 版本与迁移测试；迁移失败时可回滚并保留旧库备份。
- 偏好设置与轻量状态存 `shared_preferences`；敏感 Cookie / Token 存安全存储。
- 图片 / 封面缓存与接口临时缓存放在应用缓存目录，按 LRU / 容量清理。
- 日志为内存环形缓冲 + 可选文件，默认不无限增长。

**Data Migration：**

- 新项目从空库初始化；首版不自动迁移旧版数据，开放问题中评估导入工具。
- 每次 schema 升级提供前向迁移脚本与测试；破坏性变更必须评估并保留降级 / 备份策略。

**Privacy & Compliance：**

- PII：应用不要求真实身份，不采集设备广告标识；本地权限访问的媒体文件仅在本机读取，不上传。
- 数据删除：用户可清理播放历史、缓存、日志、收藏 / 歌单，及移除导入的源配置与登录态。
- 审计日志：仅本地运行日志，默认不上传；导出文件由用户自行保管。

---

## Design & UX Requirements

### User Experience Principles

1. **内容优先、控件克制：** 视频 / 直播页面以画面为主，控制层按需显隐；不把全局设置塞进播放页，只留与当前条目强相关的调整（遵循“只影响这一条的留在播放页，影响每条的放设置”）。
2. **单手可达与手势明确：** 主要操作位于拇指区；视频流底部紧凑控制栏，互动放侧边；点按、横拖、竖滑、边缘滑动手势互不误触。
3. **状态诚实：** 加载、空态、失败、受限、无权限分别呈现；说明原因并给可操作按钮（重试 / 换源 / 登录 / 打开内容源），禁止假成功、假数量、假按钮。
4. **跨端一致但不硬仿：** 同一功能在三端尽量一致；平台安全区、返回手势、权限、小窗与后台行为按平台规范适配。
5. **可恢复：** 失败不丢当前列表 / 播放进度；退出重进可继续；关键操作（清空历史、导出登录态、删除歌单）二次确认。

### User Flows

**Primary Flow（搜索并播放音乐）：**

1. 启动进入发现 / 音乐页，点击搜索。
2. 选择搜索范围（默认歌曲），输入关键词并提交。
3. 展示跨源结果（部分源加载可渐进呈现）；点击条目开始播放。
4. 迷你播放条显示进度，点击展开全屏播放页，查看封面与歌词。
5. 可选：收藏、加入歌单、切换音质、设置循环模式或定时关闭。

**Alternative Flows：**

- 取流失败：显示失败分类 → 重试 / 换源找同款 / 打开内容源检查开关与登录态。
- 当前源被关闭：结果中不再包含该源；若全空则引导开启源。
- 视频流无可用视频：单条显示失败卡片，可继续滑下一条；整页失败显示重试。
- 直播间取不到直链：自动尝试网页兜底；仍失败显示原因与重试。
- 平台能力不支持：按钮不展示或在设置中注明不可用，不提供空操作。

### Visual Design

**Design Assets：** 设计稿与视觉规范待 M0–M1 细化；本 PRD 只约束信息架构、交互与可访问性，不在文档阶段锁定像素级视觉。

**Key Screens：**

- 发现（推荐 / MV / 听书 / 电台）
- 搜索（五范围 + 结果列表 + 综合卡片）
- 音乐 / 全屏音乐播放（封面、歌词、队列、音质、模式、定时）
- 视频流 / MV 全屏播放 / 评论面板 / 弹幕设置
- 直播列表（推荐 / 分区 / 关注 / 搜索）与直播间（播放、弹幕、输入条、画质、全屏）
- 我的（收藏、历史、歌单、本地音乐、入口到设置）
- 设置（内容源、外观、网络节奏、视频播放、本地音乐、缓存、日志、关于 / 更新）
- 内容源管理（列表、筛选、主力源、探测、登录与导入导出）

**Design System Components：**

- 主题 token：颜色（深 / 浅）、字体层级、间距、圆角、阴影、动效时长；禁止页面内散落硬编码颜色（旧版 Q9 反例）。
- 通用组件：内容行 / 卡片、封面与占位、分页列表、空态 / 错误态 / 加载态、底部弹层、确认对话框、开关 / 滑杆 / 芯片、全局迷你播放条、通知卡片。
- 播放控件：播放 / 暂停、进度条（拖动预览 / 吸附）、倍速 / 画质 / 分 P 选择器、弹幕开关与设置、手势层。
- 直播组件：房间卡片、来源标识、分区选择、弹幕列表 / 输入条 / 表情网格、直播间控制栏。

### Interaction Patterns

- 视频流：上下滑切换；点按画面播放 / 暂停；横向拖动相对 seek；竖滑不触发误暂停。
- 画面边缘亮度 / 音量拖动与中央手势分区；直播流禁用 seek。
- 底部弹层用于评论、弹幕设置、画质 / 分 P / 节点选择；面板与键盘互斥，弹出时留出安全区。
- 列表图片懒加载，首屏骨架；下拉刷新与触底分页；分页失败保留已有内容并提供重试。
- 控件自动隐藏（视频 / 直播播放中数秒后隐藏，输入 / 菜单打开时不隐藏）。

### Accessibility (a11y)

**Requirements：**

- 文本对比度达到 WCAG AA（正文 ≥ 4.5:1，大文本 ≥ 3:1）。
- 屏幕阅读器可识别主要按钮（播放 / 暂停 / 进度 / 弹幕 / 设置 / 返回 / 发送等）的语义标签与状态。
- 支持系统字体缩放；关键页面内容可滚动、不被固定高度裁切。
- 可点击热区不小于 44×44 dp（移动端）；焦点态清晰。
- 动效可跟随系统“减少动态效果”（必要时）。
- 不以颜色作为唯一状态指示（如错误 / 选中同时有文字或图标）。

**Testing：**

- [ ] Android TalkBack / iOS VoiceOver 主流程冒烟（启动 → 搜索 → 播放 → 设置）
- [ ] 关键页面色彩对比度检查
- [ ] 大字体 / 横屏布局检查
- [ ] 组件语义标签单元 / Widget 测试

### Responsive Design

**Breakpoints：**

- 手机竖屏：< 600dp（主目标）
- 手机横屏 / 小平板：600–839dp
- 平板 / 大屏：≥ 840dp（首版保证可用，不强制多栏）

**Platform-Specific Considerations：**

- **Android：** 边缘到边缘、手势导航、返回键 / 预测返回、系统 PiP、前台服务媒体通知、分区存储、WebView 内核版本检查。
- **iOS：** 安全区与刘海 / 灵动岛、左滑返回、后台音频模式、PiP、WKWebView 限制与 Cookie 策略、ATS 网络配置、无侧载分发渠道。
- **OpenHarmony：** 安全区、返回手势、ArkWeb / AVPlayer 能力边界、媒体权限、后台 / PiP 支持需真机验证；允许部分高级能力延后。

---

## Timeline & Milestones

**Target Launch Date：** 跨端内测依赖 M5；本表为单人 / 小团队相对排期估算，具体日历日期由维护者在评审时确认。

### Phases

| Phase | Deliverables | Owner | Timebox（相对） |
|---|---|---|---|
| **M0 文档与骨架** | PRD、Flutter 迁移基线清单、架构方案；Flutter 工程骨架、主题 / 路由壳、分析门禁 | 维护者 / 开发 | 已完成文档设计；骨架 1–2 天 |
| **M1 基础设施与可行性 Spike** | 网络网关、存储、日志、错误模型；声明式源最小闭环；三端播放 / WebView 能力 Spike 结论 | 开发 | 1–2 周 |
| **M2 音频 MVP** | 发现推荐、五范围搜索基础、专辑 / 音乐人、音乐源核心、音频播放、歌词、收藏 / 历史 / 歌单、本地音乐、设置基础、主要源接入 | 开发 | 3–4 周 |
| **M3 源完整化与稳定性** | 30 个点播源对照补齐、声明式引擎完整能力、脚本源、内容源页、登录 / 体检 / 导入导出、网络节奏、离线解析测试 | 开发 / 测试 | 3–4 周 |
| **M4 视频与直播** | 视频流、MV 全屏、弹幕、评论、视频设置、直播四源、直播间、网页兜底、按源弹幕、关注与状态轮询、缓存 / 日志 / 更新 | 开发 | 4–5 周 |
| **M5 跨端与内测** | iOS 核心适配与验收、OpenHarmony 核心适配与验收、性能 / 无障碍、缺陷收敛、发布准备（签名 / 隐私说明 / 验收记录） | 开发 / 测试 / 维护者 | 3–4 周 |

### Key Milestones

- **M0：** 三份文档合入 `docs/`；工程骨架可静态分析；分支与提交规范确认。
- **M1：** 首个声明式源端到端跑通；播放后端与 WebView 平台能力差异出结论（可行 / 降级 / 延后）。
- **M2：** Android 上音频主链路闭环，可日常听歌 / 听书 / 电台。
- **M3：** 0.28.1 点播源与源管理能力对齐（对照清单可核验）。
- **M4：** 视频与直播主链路闭环，Android 功能对照 P0 全部通过。
- **M5：** iOS P0 通过、OpenHarmony 核心通过，完成内测版验收与发布说明。

---

## Risks & Mitigation

| Risk | Impact | Probability | Mitigation Strategy | Owner |
|---|---|---|---|---|
| 第三方站点接口 / 签名变更，源失效 | High | High | 源与 UI 解耦；解析器离线 fixture 回归 + 可选在线探针；错误分类与换源；能力位如实反映 | 源维护 / 开发 |
| OpenHarmony Flutter 适配版本与插件生态滞后 | High | High | 对齐 CPF-Flutter 稳定线并锁定版本；优先选择已验证适配的插件；关键缺口自研 ArkTS 适配；允许特性滞后但核心可用；M1 先做 spike | 开发 |
| iOS 无法等价实现隐藏 WebView 现签 / 请求拦截 | High | High | 能力位降级；iOS 隐藏或改用原生接口；必要时仅保留登录 WebView；不承诺与 Android 完全等价；App Store 合规评审 | 开发 / 维护者 |
| 视频格式跨端不一致（FLV / DASH 双轨 / HLS） | High | Medium | `PlaybackBackend` 抽象；Android 用 Media3；iOS / OHOS 按实际支持降级清晰度或说明不支持；M1 真机验证并记录矩阵 | 开发 |
| 直播 / 视频 PiP、后台播放、通知控制平台差异 | Medium | High | 平台能力位 + 设置项按可用性展示；M1 先验 Android / iOS / OHOS 可行性；未验证不标已支持 | 开发 / 测试 |
| 重写范围膨胀，迟迟无法闭环 | High | Medium | 按迁移基线清单分 P0/P1；先完成音频闭环再视频 / 直播；明确不做列表；每阶段可停可验收 | 维护者 / 开发 |
| 源解析与协议代码量超出预期（4 手写 + 26 配置） | High | Medium | 优先移植 / 重写声明式引擎复用配置语义；批量测试与导入导出降低调试成本；源逐个独立提交与验证 | 开发 |
| iOS / OHOS 构建与设备环境缺失导致验证不充分 | High | Medium | 明确本地 / CI 能力边界；需要 macOS / DevEco / 真机资源；未验证项在验收表中显式标注；先交付 Android 内测 | 维护者 |
| 版权 / 平台条款 / 应用商店审核风险 | High | Medium | 保留免责声明；不内置内容、不绕过付费 / DRM；审核说明透明；必要时调整源范围或分发方式 | 维护者 |
| 旧架构问题在新工程复现（巨型状态、硬编码、假能力） | Medium | Medium | 架构门禁：按域状态、源隔离 lint / 检查脚本、主题 token、能力位与实现对齐测试、代码评审清单 | 开发 |
| 性能问题（大列表、解析阻塞、播放器切换卡顿） | Medium | Medium | 分页 / 懒加载 / 缓存、解析 offload、取消旧请求、profile 模式基准测量；M4 集中优化 | 开发 |
| 敏感登录态泄露（日志 / 导出 / 仓库） | High | Low | 日志脱敏测试、导出二次确认、CI 密钥扫描、示例与测试不含真实 Cookie；`.gitignore` 排除本地配置与密钥 | 开发 / 测试 |

### Contingency Plans

**如果 OpenHarmony 侧核心插件在目标版本不可用：**
- Action：优先切换已适配的社区版本 / 自研最小 ArkTS 插件；仍不可用则该功能在鸿蒙端隐藏并记录缺口，不阻塞 Android / iOS 主线。
- Decision maker：项目维护者。
- Trigger：M1 Spike 或 M5 验收时核心能力（音频播放 / 网络 / WebView 至少一项）无法在目标 SDK 构建通过。

**如果 iOS 侧隐藏 WebView 现签无法实现或审核受阻：**
- Action：将依赖该能力的站点功能标记为 Android / OHOS 专属；iOS 保留公共接口与登录能力；更新迁移基线清单与商店说明。
- Decision maker：维护者。
- Trigger：M1 技术验证确认 WKWebView 无法满足或审核反馈拒绝。

**如果视频 FLV / DASH 双轨在 iOS / OHOS 无法原生播放：**
- Action：按能力切换到 HLS / MP4 可用档；无可用档时提示不支持；长期再评估引入其他播放内核（需评估包体、许可与性能）。
- Decision maker：开发负责人。
- Trigger：M4 真机播放矩阵出现不可播源。

---

## Dependencies & Assumptions

### Dependencies

**内部：**

- [ ] `master` 0.28.1 仅作只读参考：功能口径、协议结论、声明式源语义与测试样本（脱敏后）。
- [ ] `flutter` 分支文档与工程骨架先合入，再开始功能开发。
- [ ] 每个里程碑输出可核验的验收记录与测试。

**外部：**

- [ ] Flutter 官方 SDK（Android / iOS）与 CPF-Flutter 适配 SDK（OpenHarmony），版本锁定。
- [ ] Xcode / macOS 构建环境（iOS）、DevEco Studio / HarmonyOS SDK 与真机（OpenHarmony）、Android SDK 与真机 / 模拟器。
- [ ] 关键插件适配：状态管理、路由、网络、音频后台、视频播放、WebView、安全存储、文件选择；需在 M1 核验目标平台支持情况与许可证。
- [ ] 可选更新检查托管渠道与发布签名 / 分发配置（不进入仓库）。

### Assumptions

- 项目无自有服务端，所有内容能力依赖第三方站点公开接口与用户自备登录态；接口可访问性不由项目控制。
- 重写允许改变内部架构、数据表与视觉细节，但须保留用户可感知的核心功能与操作语义。
- 首版以 Android 为功能验收主平台，iOS 跟进核心流程，OpenHarmony 允许部分新特性 / 平台增强滞后。
- 维护者具备或可协调 iOS / OpenHarmony 构建与真机验证资源；当前共享 Linux 环境只能覆盖 Dart 静态分析与部分单元测试。
- 不引入与内容无关的商业化模块；若未来引入需单独评审。
- 文档与代码同步更新：功能范围、优先级或能力位变化必须回写迁移基线清单与架构文档。

---

## Open Questions

Track unresolved items that need decisions:

- [ ] **Q1：旧版数据迁移是否纳入首版？**
  - **Context：** 旧版有收藏、历史、歌单、登录态等本机数据；迁移可降低老用户流失，但绑定旧数据格式会增加测试与兼容成本。
  - **Options：** A）首版不迁移，后续提供导出 / 导入工具；B）首版提供收藏 / 历史 JSON 导入；C）全量迁移（含登录态）。
  - **Owner：** 项目维护者
  - **Deadline：** M2 开始前

- [ ] **Q2：iOS 与 OpenHarmony 的功能边界与分发方式？**
  - **Context：** 隐藏 WebView 现签、FLV / DASH、PiP、后台播放、应用商店 / TestFlight / 侧载策略会显著影响实现与验收。
  - **Options：** A）iOS 仅核心功能 + 登录；B）为 iOS 引入额外播放内核；C）先做 Android / OHOS，iOS 延后。
  - **Owner：** 维护者 / 开发
  - **Deadline：** M1 Spike 后

- [ ] **Q3：视频流与 MV 是否合并为同一入口？视频槽与 MV 槽是否拆分？**
  - **Context：** `master` 遗留两个产品决定（见 0.28.1 文档 §4.3），影响发现页、搜索范围与主力源槽位。
  - **Options：** A）保留现状分入口；B）合并入口、以筛选项区分；C）保留入口但拆分主力源槽。
  - **Owner：** 项目维护者
  - **Deadline：** M4 开始前

- [ ] **Q4：更新检查渠道与发布签名 / 版本号规则？**
  - **Context：** 新分支需要独立的版本体系与分发方式；`master` 的更新检查与签名只适用于 Android 旧包。
  - **Options：** A）GitHub Releases 检查 + 手动下载；B）平台应用内更新（若商店允许）；C）首版仅展示当前版本与仓库链接。
  - **Owner：** 维护者
  - **Deadline：** M4 结束前

- [ ] **Q5：是否保留“砚流 / 砚听”名称、图标与 MIT 许可边界？**
  - **Context：** README 已说明名称与图标不在 MIT 授权范围；Flutter 重写作为主力分支需确认品牌与发布归属。
  - **Owner：** 项目维护者
  - **Deadline：** M5 发布准备前

- [ ] **Q6：配置与脚本源是否需要社区分享 / 订阅机制？**
  - **Context：** 用户导入导出已规划；在线订阅会引入远程代码执行与安全审核风险。
  - **Options：** A）仅本地文件导入导出（首版）；B）后续受信源列表 + 签名校验。
  - **Owner：** 维护者
  - **Deadline：** M3 后评估

---

## Stakeholder Sign-Off

| Stakeholder | Role | Review Status | Approved | Date |
|---|---|---|---|---|
| 项目维护者 | Product / Project Lead | ⏳ Pending | ☐ | - |
| Flutter 开发负责人 | Engineering Lead | ⏳ Pending | ☐ | - |
| 源适配维护 | Domain / Source Maintainer | ⏳ Pending | ☐ | - |
| 测试与发布负责人 | QA / Release | ⏳ Pending | ☐ | - |
| 安全与合规审查 | Security / Compliance | ⏳ Pending | ☐ | - |

---

## Appendix

### References

- 仓库 `README.md`：分支定位、平台目标与免责声明（当前分支）。
- `master` 0.28.1 文档（历史参考，位于 `master` 分支 `docs/`）：
  - `docs/砚听-改进清单.md`（现状、口径、待办、结构与质量债）
  - `docs/砚听-声明式源.md`（声明式源、脚本源、中间层、主力源机制）
  - `docs/砚听-硬编码审计.md`（硬编码审计与边界）
  - `docs/砚听-解析器回归底座.md`（解析器在线回归方式）
- [Flutter 迁移基线清单](Flutter迁移基线清单.md)（本分支）
- [架构方案](架构方案.md)（本分支）

### Related Documents

- [docs/Flutter迁移基线清单.md](Flutter迁移基线清单.md)：`master` 0.28.1 → Flutter 功能逐项对照、优先级与跨端差异。
- [docs/架构方案.md](架构方案.md)：跨端可行性、技术选型、目录结构、数据与播放架构、测试策略与里程碑。

### Glossary

- **内容源（Source）：** 一个外部内容站点的适配单元，可为手写实现、声明式 JSON 配置或脚本源。
- **声明式源：** 用 JSON 描述请求、字段提取、取流与签名等能力的源；支持 `json` / `regex` / `dom` 三种取数形态。
- **脚本源：** 在目标站点页面上下文执行 JS 并通过受控桥回传结果的源，适合页面现签 / XHR 取数等协议。
- **手写源：** 以 Dart 代码实现的协议适配器，用于请求体加密、DASH 合流、WBI、页面现签、直播取流 / 弹幕 / 关注等声明式难表达能力。
- **中间层 / Hub：** 聚合多个源、处理分页、去重、失败收敛、主力源优先与缓存的领域服务层。
- **主力源（Primary Source）：** 用户为某类内容指定的优先来源；不可用时按优先级回退。
- **能力位（Capability Flag）：** 源或平台声明是否支持某项能力的布尔 / 枚举，界面据此决定入口显隐与降级。
- **页面现签：** 通过在站点真实页面中执行其脚本 / 拦截请求获得动态签名或接口数据；受平台 WebView 能力限制。
- **PiP：** Picture-in-Picture，系统画中画。
- **DASH 双轨：** 音视频分离的流，需要客户端分别取流并合流播放。
- **SourceIssue / Notice：** 统一错误 / 提示模型，区分网络、风控、登录、版权、解析、不支持等类别，并可携带用户可执行动作。

### Change Log

| Version | Date | Author | Changes |
|---|---|---|---|
| 1.0 | 2027-01-02 | 砚流 Flutter 重写项目组 | 初版：基于 `master` 0.28.1 与重写目标编写 PRD，确定范围、优先级、跨端原则与验收口径 |
