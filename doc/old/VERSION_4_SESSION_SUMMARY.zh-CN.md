[English summary](VERSION_4_SESSION_SUMMARY.md) | **简体中文原文**

# Local Connect V4 Session Summary

> **文档状态：SUPERSEDED SESSION SNAPSHOT / 历史归档。**
> **快照时间：截至 2026-07-08；归档时间：2026-07-15。**
> **已完成：** 本文记录了 V4 从测速工具向 BLE 附近发现、Profile、聊天和媒体原型演进的过程，其中一部分修复仍存在于当前代码。
> **未完成：** 文中多项“推荐下一步”仍未实现，尤其是统一连接状态机、实时音视频兼容、审查模型与产品级 UI。
> **已舍弃或过时：** 跨 iOS/HarmonyOS 当前暂停；早期 Profile manifest/PROFILE_CHUNK 描述已由通用 FILE_CHUNK 替代；旧构建状态和“当前风险”不再代表 2026-07-15 工作树。
> **当前依据：** [../CURRENT_STATE_AND_AUDIT.md](../CURRENT_STATE_AND_AUDIT.zh-CN.md)。

本文整理本轮 session 以及前面相关 session 中围绕 V4 的重点：已经完成的功能、实测暴露的问题、对应修复方向、当前状态和后续建议。它不是路线图，而是阶段性工程记录，方便之后继续开发或回滚定位。

## 当前上下文

- 当前本地分支：`master-3`
- 当前目标版本：Git version 4 / Local Connect V4
- 最新验证：最近一次代码改动后曾运行 `.\gradlew.bat assembleDebug`，构建通过；本文档新增后没有重新构建，因为只改文档。
- 当前工作区状态：已有大量未提交 V4 改动，包含 profile、聊天、BLE、Wi-Fi Direct、实时音视频、语言资源、跨平台文档等。

## V4 总体方向

V4 从 V3 的双机 Wi-Fi Direct 测速工具，扩展成一个近场 dating / local social app 原型：

- 附近的人发现
- 快速查看对方 profile
- 建立私密本地直连
- 文字、语音、图片、视频消息
- 实时语音和实时视频
- 本地端侧内容审查
- 中英文可切换 UI
- 后续支持 Android / iOS / HarmonyOS 跨平台互通

核心产品原则仍然是：数据优先在两台设备之间本地传输，不依赖中心服务器。

## 分支和版本管理记录

本轮工作中多次围绕“重新 fork 当前本地 branch”“mark 当前 GitHub branch”“重新开分支作为 Git version 4”推进。当前代码实际停留在 `master-3` 工作区上，包含 V4 功能堆叠。

后续建议：

- 在继续大改之前，先把当前状态提交成一个清晰 commit，例如 `v4-session-baseline`。
- 如果要做风险较大的协议替换或 WebRTC 实验，从当前状态再新建实验分支。
- 文档、协议、UI 三类改动最好分 commit 保存，便于之后定位设备实测问题。

## 网络连接与会话协议

### 已完成重点

- 保留 Android <-> Android 的 Wi-Fi Direct 主路径。
- 支持客户端通过 BLE 扫描附近主机。
- BLE 发现后可以先看到对方 profile 预览，再决定是否进入聊天。
- 主机 session 端口已支持随机化，降低第三方猜测固定端口的风险。
- `SignalChannel` / `ChatSession` / speed test 相关逻辑开始支持随机端口和默认端口 fallback。
- 测速端口和聊天/信令端口逐渐分离，避免“测速可用但聊天状态不同步”的问题继续扩大。

### 实测问题和修复方向

- 曾出现把调试 IP 改到 `192.168.4.4` 后，客户端能搜到人但测速失败。重点问题是 IP/端口发现和真实会话 socket 没完全统一。
- 曾出现“可以测速，但 enter chat 后对方没有提示”的问题。修复方向是让信令通道成为聊天进入状态的唯一可信来源，而不是只依赖 UI 状态。
- 曾出现随机端口和可变码率修改后，BLE profile 只能显示 default filler。修复方向是把 BLE 预览、Wi-Fi full profile、session 端口协商分层处理，避免某一层失败时污染另一层 UI。

### 当前风险

- 随机端口需要所有入口保持同一份 session 描述，否则会出现“发现成功、测速成功、聊天失败”的分裂状态。
- Profile 大媒体如果直接塞进 JSON full profile，可能让信令通道压力过大。后续应迁移到 `FILE_CHUNK` 或专门 profile media transfer。

## BLE Profile 加载

### 已完成重点

- BLE 广播/扫描用于“附近的人”列表。
- 初始 profile 弹窗不再只依赖 filler smiley，已支持从对方 profile 读取昵称、基础信息、缩略图和部分 prompt。
- Profile 加载被拆成两层：
  - 第一层快速显示基础信息。
  - 第二层继续加载图像、音频、视频等详细内容。
- Profile 弹窗右上角加入圆形加载进度，用来表示详细 profile 还在补全。
- `UserProfile.toPreviewJson()` 承担 BLE / SignalChannel 轻量预览；`toNearbyProfileJson()` 目前保留为较完整预览候选格式，但不再作为主交换路径。聊天 TCP 详细资料已改成 shell profile + manifest + media chunks。

### 用户反馈过的问题

- 客户端第一次连主机时看到 filler 照片，而真实聊天界面里照片正确。
- 图片曾经非常糊。
- 预览弹窗中语音 prompt 只显示成 text prompt，不能点开听。
- 进入聊天后无法重新点击对方 profile 看完整详情，只剩 snapshot。
- 最新反馈中，期望不是“先显示笑脸等待，最后还是粗略信息”，而是：
  - 可以短暂等待。
  - 先显示粗略信息。
  - 圆形进度继续转。
  - 最后拿到可查看照片、可播放视频、可播放语音的详细 profile。

### 当前实现方向

- BLE 只适合承载小预览，不适合传完整视频。
- 详细 profile 应该在 Wi-Fi 建立后通过 full profile 或 chunked media transfer 补齐。
- 预览图可以先传极小 thumbnail，再补 medium/full image，形成“先模糊后清晰”的体验。

### 当前风险

- （2026-07-08 更新：本条描述的"profile-specific chunk 帧"方案已被取代。）现状：资料媒体以文件存储（`filesDir/profile-media/`），聊天 TCP 先发 profile shell（描述符+缩略图），再用通用 `FILE_CHUNK(purpose=profile)` 按 `mediaId` 流式补齐，SHA-256 校验 + `FILE_CONTROL` 续传，接收端按项渐进升级。下面的"manifest + chunk 拉取"目标已经以这种形式实现。仍待做：进程死亡后的持久续传。

## Profile 编辑和展示

### 已完成重点

- Profile 从简单资料卡升级为接近 dating app 的 richer profile。
- 支持照片、视频、text prompt、prompt 录音、基础信息、更多下拉选项。
- 支持最多 10 个 text prompt。
- Text prompt 可以保存语音回答。
- 录音后可以自己播放检查。
- 新增语音识别尝试：保存录音时，同时给出可编辑文本。
- 主页/profile 编辑页已重构成更像 Local Connect 风格的深色 canvas。
- 照片、视频、prompt 开始以混合 block 的方式组织，而不是媒体区和文字区完全分裂。
- 删除照片/视频改为右上角小圆圈确认删除。
- 上移/下移按钮已移除，改用长按拖动排序。

### 最近修复点

- 拖动时之前只有动画，真实顺序没有改变；已加入容器级 drag/drop 和 `reorderProfileBlock(from, to)`，让列表数据也随之改变。
- Text prompt 下拉菜单字体在深色背景上看不清；已调整文本颜色。
- Prompt 录音集成 `SpeechRecognizer`，识别结果写回可编辑文本字段。

### 用户设计方向

用户希望 profile 像 Apple 软件哲学一样，基础信息、照片、视频、文字 prompt 不应割裂，而应自然组成一个 profile 页面。也就是说：

- 不要“上面媒体、下面表单”的工具感。
- 每个资料 block 可以是照片、视频、prompt、基础信息或组合内容。
- 基础信息也应该像 profile 内容的一部分，而不是后台设置项。

### 当前风险

- Android `SpeechRecognizer` 在部分国产 ROM 上可能不可用或行为不一致。
- 语音识别和正在录音可能在部分设备上抢占麦克风，需要继续实测。
- 拖拽排序需要在多种屏幕尺寸上继续验证触控体验。

## 聊天和消息

### 已完成重点

- 建立聊天后自动交换 profile。
- 支持文字消息、语音消息、图片/视频消息。
- 收到的文字走本地 `ContentModerator` 审查管线。
- 增加中英文资源，UI 可在中英文间切换，并为后续语言扩展留出资源结构。
- 聊天页 profile 卡片可以点击查看更完整的对方资料。

### 用户反馈过的问题

- 一方退出 chat 后，另一方仍提示 peer entered chat。
- 某些情况下双方手动进入聊天界面后仍显示等待对方 profile/等待对方进入。
- 之前词“奶子”没有被过滤。

### 当前风险

- “进入聊天”“离开聊天”“连接断开”“profile 已更新”需要统一成明确状态机。
- 审查词表仍然只是规则管线，后续如果要做语音和图片审查，需要端侧 ASR / image classifier。

## 实时语音和视频

### 已完成重点

- 实时视频从单向变成双向，之前“主机能看到客户端，客户端看不到主机”的问题已修复。
- 实时视频加入可变码率/画质方向，并在调试时显示码率、fps 等指标。
- 视频通话期间点击实时语音导致崩溃的问题已处理，语音/视频按钮状态开始互斥或更安全。
- 最后一排聊天按钮重新排版，缓解拥挤。
- 实时音频采集从 `VOICE_COMMUNICATION` 调整为 `MIC`，规避部分机型音频路由/回声处理异常。
- Audio debug 信息增加 TX/RX kbps、fps、peak 等指标。

### 用户反馈过的问题

- K70 Ultra 曾经不管做主机还是客户端都收不到对面视频。
- 两台手机距离不到 1 米时视频仍然很卡，上传测速可达 100 Mbps，说明瓶颈不是链路带宽，而是协议/编码/帧发送方式。
- 实时语音一度只能在说话手机上听到播放器返回声，对面听不到。
- 后来出现声音不对称：K70 Ultra 说话，小米听不到；小米说话，K70 Ultra 能听到。
- 用户希望 debug 信息像 YouTube stats 一样，显示 codec、current/optimal resolution、connection speed、network activity、buffer health 等。

### 当前判断

- 视频卡顿更可能来自 MJPEG/帧编码/帧调度/包大小限制，而非 Wi-Fi 带宽。
- 如果底层仍以很小 packet 或频繁 flush 发送，吞吐会被协议开销和调度拖垮。
- 长期建议迁移到 WebRTC 或至少使用更合理的 UDP/RTP-like packetization 和编码器输出帧。

### 当前风险

- 实时音频的设备差异很大，特别是小米/红米 ROM 对麦克风、听筒、扬声器、蓝牙和回声消除策略可能不同。
- 当前 debug 指标能帮助判断有没有采到音、有没有发出、有没有收到、有没有播放，但还需要实机对照确认。

## 性能测试和包大小

### 已完成重点

- 保留 latency、download、upload、full test。
- 可在调试时显示更多网络和媒体指标。
- 曾修复“测速失败提示 Failed to connect to 192.168.4.4”的方向性问题。

### 用户重点反馈

- package 仍像是以 480B 左右发送，影响图片、profile 和视频加载速度。
- 图片虽然变清楚，但等了好几秒，希望能加速，或者像 progressive JPEG 一样先模糊再清晰。

### 后续建议

- Profile 图片采用多级资源：
  - tiny thumbnail：几 KB，BLE 或第一帧快速展示。
  - medium preview：几十 KB，Wi-Fi 建立后快速替换。
  - full image/video：后台 chunk 拉取。
- 传输层增加 chunk size 可配置和吞吐 debug：
  - chunk bytes
  - chunks/sec
  - payload kbps
  - socket write wait
  - dropped/retried chunks
- 大文件不要走 BLE，也不要长期塞进 JSON base64。

## Wi-Fi 退出和恢复

### 已完成重点

- 客户端退出 pair/chat 时尝试释放 pair transport。
- 聊天媒体现在写入本次会话 cache 子目录，并在聊天页销毁时删除；个人 profile 仍持久化在本机。
- `WifiRestoreHelper` 记录进入配对前的 Wi-Fi 信息。
- 退出后尝试 unbind process network、reconnect/reassociate。
- `MainActivity.onResume()` 也会再次尝试释放绑定并重连原 Wi-Fi。

### 当前限制

Android 10+ 对 Wi-Fi 自动切换限制较多。App 可以释放网络绑定并请求系统重连，但不总能强制无感切回原 Wi-Fi。部分 ROM 可能仍要求系统判断、用户确认或等待一段时间。

## 跨平台计划

已新增 `CROSS_PLATFORM_COMMUNICATION_PLAN.md`，核心结论：

- Android <-> Android：继续用 BLE + Wi-Fi Direct / WifiNetworkSpecifier + TCP/UDP。
- iOS <-> iOS：不能照搬 Android Wi-Fi Direct，应使用 MultipeerConnectivity 或 Network.framework peer-to-peer。
- HarmonyOS <-> HarmonyOS：优先研究 DSoftBus / distributed soft bus。
- 跨平台之间：发现和配网可以平台专有，但一旦拿到 IP path，就统一使用 Local Connect shared protocol。

共享协议建议包括：

- `HELLO`
- `PROFILE_PREVIEW`
- `PROFILE_FULL`
- `CHAT`
- `FILE_CHUNK`
- `CALL_SIGNAL`
- `MEDIA_STATS`

## 当前最重要的未完成事项

1. Profile 详细加载协议化
   - 从“JSON 一把塞”改为 preview + manifest + chunked media。
   - 确保首次 profile 弹窗最终能展示可播放语音、可播放视频、清晰照片。

2. 聊天状态机收敛
   - 明确 peer entered / peer left / reconnecting / connected / profile syncing。
   - 修复一方进入聊天另一方无反应的所有边界情况。

3. 实时音频设备兼容
   - 用 debug 指标确认每台设备的 capture/send/receive/playback 哪一步失败。
   - 针对 K70 Ultra 和小米做 AudioRecord / AudioTrack / audio mode / speakerphone 的组合测试。

4. 实时视频协议升级
   - 继续优化 MJPEG 只能短期止血。
   - 中期至少改更大 chunk、更少 flush、帧率自适应。
   - 长期建议接入 WebRTC 或硬编码 H.264 + RTP-like UDP。

5. Profile 编辑体验打磨
   - 拖拽排序继续实机验证。
   - 基础信息与媒体/prompt 更深度融合。
   - 删除、插入、录音识别、视频预览都需要统一交互语言。

6. 审查能力补齐
   - 规则词表继续扩充。
   - 语音消息需要 ASR 后审查。
   - 图片/视频审查需要单独端侧模型或抽帧策略。

## 推荐下一步

- 先提交当前 V4 状态，避免后续协议重构时丢失可运行版本。
- 下一轮优先做 profile media transfer：
  - `PROFILE_PREVIEW`
  - `PROFILE_FULL_MANIFEST`
  - `FILE_CHUNK`
  - progress ring
  - audio/video playback readiness
- 同时用现有 debug 面板定位实时音频不对称问题，先确认是采集失败、发送失败、接收失败还是播放失败。
