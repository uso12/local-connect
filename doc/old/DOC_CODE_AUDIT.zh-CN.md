[English summary](DOC_CODE_AUDIT.md) | **简体中文原文**

# Local Connect V4 — 文档与代码对照核实报告

> **文档状态：SUPERSEDED / 历史归档。**
> **覆盖时间：2026-07-07 至 2026-07-08；归档时间：2026-07-15。**
> **已完成：** 本文记录的部分缓存清理、媒体文件化、FILE_CHUNK、EXIF/采样解码、若干 BLE 与音视频崩溃修复已进入当前工作树。
> **未完成：** 本文后段列出的发送队列优先级、真实音频内容审查、孤儿缓存清扫、生产级实时音视频等仍未完成。
> **已舍弃或被替代：** 早期 ProfileTransfer/PROFILE_CHUNK、Profile 媒体 base64、UDP 音视频等方案已被后续实现替代。本文顶部的旧代码行号、旧 lint 状态和部分“已修复”声明不再作为当前事实。
> **当前依据：** [../CURRENT_STATE_AND_AUDIT.md](../CURRENT_STATE_AND_AUDIT.zh-CN.md)。

> 工程核实报告 · 只读扫描生成，首次核实未修改任何代码。
> 逐条核对 `README.md`、`VERSION_3_PLAN.md`、`VERSION_4_PLAN.md`、`VERSION_4_SESSION_SUMMARY.md`、
> `CROSS_PLATFORM_COMMUNICATION_PLAN.md` 中的技术声明与代码的实际行为，标出一致 / 部分一致 / 矛盾之处，
> 并给出改进建议与跨设备（Android⇄iOS⇄HarmonyOS）落地时可预见的问题。

- 首次核实分支：`master-3`（工作区含大量未提交改动）
- 首次核实范围：4 个子系统 · 23 项文档声明
- 首次核实日期：2026-07-07
- 复核记录：见文末[《2026-07-08 复核》](#2026-07-08-复核修复验证)

---

## 核实结果总览（2026-07-07）

23 项可验证的文档声明中，约一半完全成立；其余部分要么是文档滞后于代码的迭代（正常），要么是代码与产品承诺存在真实差距（需要处理）。

| 统计项 | 数量 |
|---|---|
| 与代码一致 CONFIRMED | 12 |
| 部分一致 / 已过时 | 6 |
| 与代码矛盾 | 5 |
| 独立发现的新风险点 | 4 |

| 模块 | 一致 | 部分一致 / 已过时 | 矛盾 / 不符 |
|---|---|---|---|
| 网络与传输层 | 4 | 2 | 0 |
| BLE 发现与配对 | 4 | 1 | 1 |
| 资料与内容审查 | 3 | 1 | 1（隐私承诺） |
| 实时语音 / 视频 | 1 | 2 | 3（协议已重写） |

### 四个最值得优先关注的发现

1. **隐私卖点"退出即焚"与实现不符**——聊天中收发的图片/语音/视频文件永久留在 `cacheDir`，全代码库找不到任何删除路径；「我的主页」资料更是持久化在 `SharedPreferences`，并非文档所说的"只存内存与缓存目录"。
2. **语音内容审查是彻底的占位符**——`KeywordModerator.analyzeAudio()` 无条件返回 `OK`，不读取传入的字节数组；文字审查词表也没有任何归一化，空格、同音字、全角数字都能绕过。
3. **实时音视频链路已从 UDP 私有分片协议重写为 TCP 整帧流**（工作区未提交）——M3 设计文档中的 RSSI 分辨率自适应表格在代码里从未落地；视频通话每次开始/结束都会泄漏一个 `cameraExecutor` 后台线程。
4. **端口协商存在一条会静默失败的路径**——非 BLE 的"直接发现 Wi-Fi Direct 群组"流程里，客户端端口协商只做一次 1.8 秒 UDP 探测，失败后悄悄回退到旧的固定端口，且没有任何提示区分"协商失败"与"真的连不上"。

---

## A. 网络与传输层

对照 `README.md` 端口约定、`VERSION_4_SESSION_SUMMARY.md`「网络连接与会话协议」一节。新增文件 `transport/SessionPorts.kt`、`wifidirect/WifiRestoreHelper.kt` 当时尚未被任何文档描述。

| 声明 | 结论 | 依据 |
|---|---|---|
| 固定端口 45678–45683 | 部分一致 | 六个端口常量仍在，但只有 UDP 45678 发现端口真正固定；`SessionPorts.random()`（`SessionPorts.kt:25-41`）在主机每次启动/重启时为 speed/signal/chat/audio/video 生成 20000–54999 随机值，旧常量降级为默认值。`HostActivity.kt:45,99` |
| 随机端口需全入口共享同一份 session 描述（文档自述风险） | 风险仍存在，仅限非 BLE 路径 | BLE 入群安全（`ClientActivity.kt:387`）；「直接发现 Wi-Fi Direct 群组」路径先重置为默认端口（`:509`），靠一次 1.8s UDP 探测学真实端口（`:518`），失败即静默留在默认值（`:520`）。测速无兜底直接超时；聊天/信令有隐藏兜底（主机同时监听协商端口+旧端口，`ChatSession.candidatePorts()`、`SignalChannel.candidatePorts()`）；实时语音/视频完全无兜底 |
| Wi-Fi Direct 2.4GHz 锁频 + legacy WPA2 加入 + WifiNetworkSpecifier | 一致 | `WifiDirectTransport.kt:215-248`（失败一次后退回默认频段重试）；`GroupJoiner.kt:27,48-56` |
| 退出后尝试恢复原 Wi-Fi | 一致（含 Android 10+ 已知限制） | `WifiRestoreHelper` 双机制：配对结束用带快照校验的 `restoreAfterPair()`；`MainActivity.onResume()` 额外调用一次性 `releaseProcessBindingAndReconnect()` 兜底 |
| 聊天重连：主机常驻监听 / 客户端 15 次重试、持续自动重连 | 一致 | `CONNECT_RETRY = 15`（`ChatProtocol.kt:34`），15 次全部失败后休眠 3 秒开启下一批，无限循环直到 `running == false`（`ChatSession.kt:109-124,146-164`） |
| SignalChannel：双向资料交换 + ENTER_CHAT 排队重发 + 弹窗 onResume 补弹 | 一致 | `SignalChannel.kt:74-83,156-186`；`HostActivity.kt:185-201,309-312`；`ClientActivity.kt:194-210,120-123` |

---

## B. BLE 发现与配对层

对照 `VERSION_4_PLAN.md` M2 / M2.1 / M1.4 各轮修复记录——这部分文档本身经历多次推翻重来，代码是唯一可信来源。

| 声明 | 结论 | 依据 |
|---|---|---|
| 广播预算 31 字节 + 昵称安全截断 ≤18 字节 | 一致（一个边界情形例外） | `truncateName()` 按字符逐个丢弃直到 UTF-8 字节数达标（`BleHostAdvertiser.kt:149-155,313-319`）。唯一例外：昵称结尾若恰好是代理对编码的 emoji，逐字符丢弃可能切开代理对，极少数情况下显示异常字形，但不会产生非法字节或崩溃 |
| CRED_CHAR 返回 {ssid,pass,ip,name} 真实群组信息 | 已过时——现在是死路径 | 该特征恒定返回 `{"error":"secure_credentials_required"}`；真正凭据只经 `SECURE_CRED_CHAR_UUID`（ECDH + AES-GCM）下发（`BleHostAdvertiser.kt:199-202,213-219,66-71`）。`GroupJoiner.kt`、`WifiDirectTransport.kt` 里仍残留"固定群组凭据"字样的旧注释 |
| 每会话随机凭据，无固定凭据回退 | 一致 | `ClientActivity` 只有同时拿到 BLE 的 `ssid` 与 `pass` 才会入群（`:337-340,388,400-416`），无硬编码凭据分支 |
| requestMtu(256) | 不符——实际是 517 | `BleScanner.kt:161` 实际请求 `requestMtu(517)`；`onMtuChanged` 无论成败都继续 `discoverServices()`（`:169-171`），因为 512 字节 ATT 硬上限才是根本约束 |
| PROFILE_CHUNK 分片协议 + 96px 头像缩略图 | 一致（含一个潜伏边界 bug） | 480 字节分片、offset 特征、96px/quality-48 缩略图均对应。潜伏问题：兼容旧版单次读取的 `legacyProfileJson` 只 strip 了 `avatar`，未 strip 语音开场白 base64，携带语音 prompt 时仍可能超 512B 截断（`BleHostAdvertiser.kt:73-75,204-211,228-229`） |
| 老设备不支持外围广播 / MTU 被拒的降级提示 | 一致 | `bluetoothLeAdvertiser == null` 与蓝牙未开启均有对应提示（`:61-65,138-142`）；MTU 协商无专门短超时，依赖 `ClientActivity` 外层 25 秒总超时兜底 |

---

## C. 资料（Profile）与内容审查

对照 `VERSION_4_PLAN.md` M1 / M4、`VERSION_4_SESSION_SUMMARY.md`「Profile 编辑和展示」「聊天和消息」两节。

| 声明 | 结论 | 依据 |
|---|---|---|
| toPreviewJson() / toNearbyProfileJson() 两级序列化 | 部分一致——中间层是死代码 | 两方法都存在且实现正确，但 `toNearbyProfileJson()` 全树未被调用；实际"完整资料"走无截断的 `toJson()`，经 `ChatSession.sendProfile` 和 `SignalChannel` 的 `profileProvider` 整块 JSON 发送——SESSION_SUMMARY 担心的"大媒体塞进 full profile 拖慢信令通道"是真实存在的风险，不是假设 |
| 资料功能面：照片/视频/10 条 prompt/语音回答/拖拽排序/语音转文字 | 一致 | `ProfileActivity.kt:95-125,189-195,377-382,479-594,660-694`；拖拽排序 `reorderProfileBlock` 真正改变底层列表；视频超 8MB 会静默降级为"仅缩略图+时长" |
| KeywordModerator 三级判定 + 图片启发式 + 视频三帧抽样 + 发出文本也审核 | 一致 | 文字固定词表 + 严格模式联系方式正则；图片是"肤色像素占比"启发式（阈值 0.42/0.58）；视频固定 0%/50%/90% 三帧复用图片审核；发出文本也先过 `analyzeText`（`KeywordModerator.kt:19-47,52-81`；`ChatActivity.kt:236-264,813-842`） |
| 收到的图片先审查后渲染，马赛克 + 点击查看原图 | 一致 | 审查在 `addMessage` 前完成；命中图片用 `inSampleSize=16` 渲染马赛克；两次点击才打开全屏（`ChatActivity.kt:737-749,563-577`） |
| "资料/聊天记录只存内存与缓存目录，退出即焚" | **矛盾** | 资料：`ProfileStore` 把含完整头像/媒体 base64 的资料 JSON 写入 `SharedPreferences`，重启后仍加载回来（`UserProfile.kt:450-464`）——与文档自己 M1 代码结构表所写"SharedPreferences 持久化"矛盾。聊天正文确实只在内存（无 SQLite/Room）。聊天媒体文件（`-in-`/`-out-` 前缀）写入 `cacheDir` 后**全代码库无任何清理路径**，只有录音失败/取消场景会主动删文件（`ChatSession.kt:213-226`；`ChatActivity.kt:99,128,225-232,500,538-550`） |

---

## D. 实时语音 / 视频通话

对照 `VERSION_4_PLAN.md` M3.1/M3.2 与 `VERSION_4_SESSION_SUMMARY.md`「实时语音和视频」一节。**此处代码明显领先于文档**：工作区未提交的改动把音视频传输从 UDP 重写成了 TCP，文档叙事（含最近一次 UDP 地址学习修复）已被架构性替换，而非局部修补。

| 声明 | 结论 | 依据 |
|---|---|---|
| UDP 45682、seq/timestamp 包头、AudioRecord(VOICE_COMMUNICATION) | 部分一致 | 16kHz 单声道 PCM16、20ms 分帧（640B/帧）都对；但传输已从 `DatagramSocket` 改为长度前缀 TCP 流，无 seq/timestamp 包头。采集源已是最新版本 `MediaRecorder.AudioSource.MIC`，非最初设计的 `VOICE_COMMUNICATION`（后者现只用于 `AudioTrack` 播放侧）（`RealtimeAudioCall.kt:31,63-83,158-192,220-221,237-239,298-301`） |
| 系统 AcousticEchoCanceler / NoiseSuppressor 按需启用 | 一致 | 均用 `isAvailable()` 判断后创建，包在 `runCatching` 里（`:101-106`） |
| UDP 45683、320×240（后降 240×180）、JPEG(45→32)、~1000B 分片 | **矛盾——协议已重写** | 当前分辨率 320×240；JPEG 质量自适应 28–58（默认 42）；完全没有 UDP 分片，视频帧整帧走 TCP 长度前缀，无 frameId/chunkIndex（`RealtimeVideoCall.kt:169-171,182-185,197-198,322-358`） |
| 单向视频靠"学习真实来源地址后回发"修复 | **矛盾（已被更彻底方案取代）** | 该补丁曾存在于 git 历史，现在整个视频链路是一条双工 TCP 连接（同 socket 并发 `sendLoop`/`receiveLoop`），"该回给哪个地址"问题被架构性消除（`:106-163`） |
| RSSI 驱动的码率/分辨率四档自适应表 | **矛盾——未实现，纯设计稿** | 全 `chat` 包搜索 `MediaCodec`/`H264`/`RSSI` 均无命中；实际"自适应"只有 `adaptQuality()`：根据本地发送队列拥塞微调 JPEG 质量与帧间隔，从不改分辨率，也无"低信号转纯语音"档位（`:322-341`） |
| "YouTube 风格" codec/分辨率/连接速度/缓冲健康调试面板 | 部分一致——只有一行文本 | TX/RX kbps、fps、峰值、丢帧数都在统计展示，但只是拼接成一行文本塞进同一个 `TextView`，无独立 codec 名称、分辨率对比、缓冲健康度字段（`ChatActivity.kt:471-481`；`RealtimeAudioCall.kt:249-281`；`RealtimeVideoCall.kt:300-341`） |

---

## 改进建议（2026-07-07 版，按优先级）

| 优先级 | 问题 | 建议方向 | 位置 |
|---|---|---|---|
| P0 | 聊天媒体文件永久留在 `cacheDir`，无清理路径 | 会话结束/退到后台时清理本会话媒体，或用带 TTL 的私有加密目录 | `ChatSession.kt:213-226`；`ChatActivity.kt:225-232` |
| P0 | `analyzeAudio()` 恒返回 OK，语音审查是假象 | 真实 ASR 前至少做响度/时长异常检测，或 UI 标注"未经审查" | `KeywordModerator.kt:49-50` |
| P0 | 非 BLE 路径端口协商失败静默回退旧端口，无诊断信息 | 探测失败时明确提示，可加一次重试 | `ClientActivity.kt:509,518-520` |
| P0 | 每次视频通话泄漏一个 `cameraExecutor` 线程 | `stop()` 补 `cameraExecutor.shutdown()` | `RealtimeVideoCall.kt:48,90-101` |
| P0 | 实时语音发送端阻塞 write，无背压/丢弃策略 | 参考视频侧丢帧策略，给音频发送加有界队列 | `RealtimeAudioCall.kt:219-223` |
| P1 | GATT 写回调缺少通用异常兜底 | `onCharacteristicWriteRequest` 补 try/catch 包裹整个方法体 | `BleHostAdvertiser.kt:282-299` |
| P1 | `SessionPorts.random()` 不检测端口是否真正空闲 | 绑定失败时重新随机化重试 | `SessionPorts.kt:25-41` |
| P1 | 旧版 BLE 单次读取兼容路径未剥离语音 prompt 音频 | `legacyProfileJson` 同时剥离 `avatar` 与 `prompts[].audio` | `BleHostAdvertiser.kt:73-75` |
| P1 | 文字审查无归一化，可被空格/同音字/全角数字绕过 | 审查前基础归一化；评估统一裁决点 | `KeywordModerator.kt:19-36` |
| P2 | `toNearbyProfileJson()` 死代码 | 接入调用链或删除并更新文档 | `UserProfile.kt:277-306` |
| P2 | M3 RSSI 自适应表与代码脱节 | 文档标注"设计目标，未实现" | `VERSION_4_PLAN.md:202-209` |
| P2 | 「退出即焚」表述与文档自身矛盾 | 拆成三句分别说明资料/正文/媒体的实际留存状态 | `VERSION_4_PLAN.md:250` |

---

## 跨设备 / 跨平台交互：可预见的实现问题（2026-07-07 版）

`CROSS_PLATFORM_COMMUNICATION_PLAN.md` 的分层思路（发现/配对可平台专有，拿到 IP path 后统一协议）方向正确，但对照当前 Android 实现细节后，能看到几类问题在跨平台阶段会被明显放大——不是文档"待办清单"式的空白，而是当前实现里已经存在、会直接阻碍 iOS / HarmonyOS 落地的具体耦合。

**Phase A「先把 Android 打稳」自查结果：** 端口拆分（`SessionPorts` 五端口分离）已完成；Wi-Fi 退出恢复部分完成（受 Android 10+ 系统限制）。但 **capability/HELLO 帧协商**与**资料分片可续传传输（FILE_CHUNK / manifest）**两项——文档 Phase A 明确列出的前置任务——当时完全没有实现：`ChatProtocol` 只有 `PROFILE/TEXT/VOICE/VIDEO/IMAGE/CALL_SIGNAL` 六种帧，无 `HELLO`、无版本号、无 `FILE_CHUNK`；完整资料仍是未分片整块 JSON 直接经 `SignalChannel`/`ChatSession` 发送。

1. **发现/配对层完全构建在 Android 专属 API 之上，无法直接迁移**——自定义 GATT 特征（`SERVICE_UUID`、`CRED_CHAR`、`PROFILE_CHUNK` 系列、ECDH + AES-GCM、6 位确认码）协议细节只存在于 Kotlin 实现里，没有独立协议文档。三端要一致，需先把协议抽成语言无关规范。
2. **端口协商搭在两套不同格式的 Android 专属信令上**——BLE 走结构化 JSON，UDP 发现走位置相关纯字符串 `"LC_HOST|name|speed|signal|chat|audio|video"`，无版本号无法扩展；这套协商本身可静默失败，跨平台场景（延迟更高、路径更陌生）会放大触发概率。
3. **媒体传输是自研 TCP 长度前缀帧 + 整帧 MJPEG，非可移植标准**——非 Android 端要跨平台通话必须重新实现这套私有帧协议；协议无能力协商，帧类型是硬编码字节枚举；音视频质量高度依赖 Android 专属 API，三端各自实现大概率导致体验不一致。M2「迁移到 WebRTC」未排期，建议重新评估自研管线三端移植成本 vs. 直接上 WebRTC 的成本。
4. **内容审查纯本地、非共享、强绑定中文语境**——词表主要覆盖中文骚扰/导流用语，发送方/接收方各自独立判断无统一裁决；跨平台后标准会进一步分裂。图片审查（像素肤色启发式）天然跨平台友好；语音审查目前空实现，选型（sherpa-onnx）方向正确但要规划模型体积对安装包的影响。
5. **"退出即焚"隐私承诺在跨平台合规场景下风险更高**——当前 Android 实现本身已不满足该承诺；若上架 App Store，Apple 隐私申报要求精确，需先在 Android 端修正；"退出即焚"应在协议层定义为显式不变量，而非依赖各平台自行理解"缓存"语义。
6. **iOS 场景下角色不对等，host IP 假设是 Android 拓扑专属的**——iOS 无 Wi-Fi Direct API，只能 Android 建热点 + iOS `NEHotspotConfiguration` 加入，"谁是主机"不再对等；`GroupJoiner.confirmHostRoute()` 的网关猜测逻辑（192.168.49.1/192.168.4.1）基于 Android WifiP2p 拓扑，host IP 需作为协议显式字段传递。
7. **进程级网络绑定（bindProcessToNetwork）是 Android 独有机制**——iOS `Network.framework` 按连接选路、HarmonyOS 又是另一套模型，协议文档应把"后续流量必须走新链路"写成平台无关的不变量，而非移植 Android 具体 API。

**文档里已提出但仍待拍板的开放问题**（`CROSS_PLATFORM_COMMUNICATION_PLAN.md` 结尾，核实时未发现代码侧已给出答案）：Android 跨平台建热点该用 Wi-Fi Direct legacy 群组凭据、`LocalOnlyHotspot`，还是普通热点？后台行为是否需要 App Store 安全，还是 v4 阶段先接受仅前台可用？HarmonyOS 目标是纯血 OpenHarmony 还是带 Android 兼容层的华为消费级机型？跨平台 v1 是否必须支持实时视频？

---

## 2026-07-08 复核（修复验证）

对 2026-07-07 夜间到 2026-07-08 凌晨完成的两轮修复逐条独立核实（不采信开发者自述，直接读当前代码判定）。核实方式：四路并行只读复查，每路只看代码，未参考另一路的结论。

### 复核结论总览

| 声明的修复 | 结论 | 一句话 |
|---|---|---|
| `analyzeAudio()` 不再恒返回 OK | 部分确认 | 只做了字节数下限 + 容器魔数嗅探，无响度/时长/内容分析；`strictMode` 关闭时（接收方可自行关）正常大小的不当语音仍会判 OK |
| 文字审查加 NFKC 归一化 | 部分确认 | 真能挡住空格拆分与全/半角替换；挡不住零宽字符插入与同音字/异形字替换（原始漏洞原样保留） |
| 聊天媒体按会话子目录 + 销毁时清理 | 部分确认 | 覆盖了 `ChatSession` 收发的图片/语音/视频（新旧协议都覆盖）；`ProfileCard.kt` 里对方 profile 语音/视频 prompt 播放仍直接写 flat `cacheDir` 且从不清理；清理只在正常 `onDestroy()` 触发，进程被系统杀死/强制停止时不会执行，且无启动时孤儿目录清扫 |
| （核对）ProfileStore 仍持久化到 SharedPreferences | 确认未变 | 与"退出即焚"矛盾，本轮修复未触及，原样存在 |
| 视频通话 `cameraExecutor` 线程泄漏 | **完全确认** | `stop()` 中 `shutdownNow()`，所有收尾路径都会走到，异常安全 |
| CameraX 回调加 `running` 状态保护 | **完全确认** | `AtomicBoolean`，跨线程可见性正确；存在良性 TOCTOU（不会用到已关闭资源） |
| 实时语音加有界丢帧队列 | **完全确认** | 8 帧（160ms）有界队列，采集/发送拆成两个线程，丢帧数真的显示在 debug 里 |
| 端口协商加重试 + 明确失败提示 | **完全确认** | 真的是两次独立探测（1.8s+2.6s），失败提示文案真的会显示且区分"协商失败"与"连不上" |
| `SessionPorts.random()` 探测端口可绑定性 | **完全确认** | 真的做 `ServerSocket` 绑定再释放的探测，非空转 |
| BLE legacy 兼容路径剥离更多字段 | 部分确认 | 字段确实按声明剥离了（avatar/media/blocks/prompt 音频），但**没有字节数硬上限**——中文资料哪怕不带任何媒体，只要填了 1 条 prompt 回答就能实测超过 512B，原始"未知用户"截断 bug 换个触发路径原样复现 |
| GATT 写回调加 try/catch | 部分确认 | 写回调本身修得对（全方法包裹、正确回 GATT_FAILURE）；但**读回调**（调用频率更高）仍只捕获 `SecurityException`，同类崩溃风险原样留在旁边一个方法里 |
| HELLO 帧 + 能力协商 | 部分确认（比开发者自述更好） | `protocol/platform/role` 三个字段写了但从没人读，是纯诊断；但 `features` 数组**真的驱动了实际的收发降级逻辑**（比如对方不支持 manifest 就退回整块发送），比开发者自己说的"仅诊断，未参与能力回退"要更完整 |
| ProfileTransfer manifest + 64KB 分片 | 部分确认 | 分片/manifest/先壳后填流程都对；但**分片丢失只会静默卡住不重传**（比通用 FILE_CHUNK 路径弱）、**中途断线不续传只能整体重来**、且**发现一个新 bug**：每发一个 64KB 分片就把整个媒体项重新完整 SHA-256 一遍，64MB 视频分片会导致上千次全量哈希，白白消耗算力还拖慢发送 |
| SignalChannel 只发 `toPreviewJson()` | **完全确认** | 信令通道本身的风险确实解除了；但同一个风险被搬进了 `ChatSession`——大 profile/视频发送会占住同一条发送队列，期间文字消息和通话信令都会被排在后面等 |

### ⚠️ 本轮复核中新发现、且严重程度较高的问题

**`RealtimeVideoCall.kt` 的发送循环几乎肯定会在每次视频通话挂断/重连时让 App 崩溃。**

```kotlin
// RealtimeVideoCall.kt:166-179（未被本轮修复触及，问题原本就在，这次复核时才发现）
private fun sendLoop(output: DataOutputStream) {
    while (running.get()) {
        val jpeg = sendQueue.poll(500, TimeUnit.MILLISECONDS) ?: continue   // 没有包在任何 try/catch 里
        ...
    }
}
```

`ArrayBlockingQueue.poll(timeout, unit)` 在线程被中断时会抛 `InterruptedException`。每次视频通话结束（正常挂断、对方挂断、或断线重连），`serveConnection()` 的 `finally` 都会对这个发送线程调用 `sender.interrupt()`（`RealtimeVideoCall.kt:149-151,161`）——而发送线程绝大多数时间正停在 `poll(500ms)` 里等待下一帧，几乎必然会在这里被中断命中。全应用没有设置 `Thread.setDefaultUncaughtExceptionHandler`，Android 上任何线程的未捕获异常都会直接杀掉整个进程，不只是崩溃这一个通话。

对照一下：`RealtimeAudioCall.kt` 里完全一样的 `queue.poll(500ms)` 调用（`:235`）这次修复时**已经**包进了 `try/catch/finally`；但视频这边的等价代码这次没有被碰到，同一个坑只填了一半。这是当前所有发现里唯一一个"几乎每次都会触发"的可复现崩溃，建议列为最高优先级。

### 更新后的优先级建议（2026-07-08）

| 优先级 | 问题 | 位置 |
|---|---|---|
| **P0（新，紧急）** | 视频通话发送线程未捕获 `InterruptedException`，几乎每次挂断/重连都会杀死进程 | `RealtimeVideoCall.kt:166-179`，参考 `RealtimeAudioCall.kt:233-248` 的安全写法 |
| P0 | 中文资料仅填 1 条 prompt 回答即可让 BLE legacy 兼容路径超 512B，复现"未知用户"截断 | `BleHostAdvertiser.kt:73-75`；`UserProfile.kt:237-278` 的 `.take(n)` 是按 UTF-16 code unit 而非字节截断 |
| P0 | `ProfileTransfer` 分片丢失/错序时静默卡住，不重传、不提示，中途断线不续传只能整体重来 | `ChatSession.kt:390-392`（对比同文件 `:455-464` 的通用 FILE_CHUNK 重传逻辑） |
| P1 | `writeProfileItemChunks` 每片都重新对整项做一次完整 SHA-256，O(n²) 级冗余哈希，接收端还根本不读这个字段 | `ChatSession.kt:622-634` |
| P1 | GATT **读**回调仍只捕获 `SecurityException`，与写回调这次修的是同一类风险 | `BleHostAdvertiser.kt:246-247` |
| P1 | 语音审查 `analyzeAudio` 的"已审查"实际只是字节数+容器魔数检查；`strictMode` 关闭时无任何内容级过滤 | `KeywordModerator.kt:52-58` |
| P1 | 对方 profile 语音/视频 prompt 播放文件（`ProfileCard.kt`）仍写 flat `cacheDir`，未纳入本轮会话级清理 | `ProfileCard.kt:195,217` |
| P1 | 端口协商重试后，"重新启用扫描按钮"的 2.5 秒计时器仍是旧的单次探测时代遗留值，短于新的最长 4.4 秒协商窗口，可能触发并发的第二次发现流程 | `ClientActivity.kt:503-506` |
| P2 | 未知帧类型（`TYPE_HELLO`/`TYPE_PROFILE_CHUNK` 等）直接抛异常断连，不是优雅降级，旧版客户端会陷入"连上即断"循环 | `ChatSession.kt:271` |
| P2 | 实时语音/视频通话仍无端口协商失败兜底（不像聊天/信令有双端口监听） | `RealtimeAudioCall.kt:165-168`；`RealtimeVideoCall.kt:~108-110` |
| P2 | 零宽字符插入、同音字/异形字替换仍可绕过文字审查（本轮未处理） | `KeywordModerator.kt:60-69` |

### 跨平台协议层进展的重新评估

`ChatProtocol`/`ProfileTransfer`/`SignalChannel` 这一轮改动，对上一版报告里「跨设备/跨平台交互」章节的 Phase A 缺口（HELLO 能力协商、资料分片可续传传输）是**真实进展，但没有完全补齐**：

- **HELLO 能力协商**：`features` 数组确实驱动了真实的收发降级分支（比预期做得更完整），但这套能力协商目前**只覆盖聊天/资料/文件通道**（`ChatSession`）。实时音视频通话（`RealtimeAudioCall`/`RealtimeVideoCall`）完全没有引入 HELLO/版本号，仍是原始报告里点名的"自研 TCP 帧、无能力协商、硬编码字节枚举"——这恰恰是跨平台里最难的一块，还没开始动。
- **资料分片传输**：manifest + 64KB chunk + "先壳后填"的体验流程已经落地，比整块 JSON 塞进信令通道进了一大步；但**不支持断点续传**（断线即整体重来，与通用 `FILE_CHUNK` 路径的续传能力不对等）、**分片丢失静默卡死不重传**，且新引入的 O(n²) 哈希 bug 在大文件场景下会重新制造"传输拖慢/占用连接"的问题——也就是说，这一步解决的是"信令通道不再塞大 JSON"，但没有完全解决"传大文件会拖慢/卡住整条连接"这个更本质的问题，只是把它从信令通道搬到了聊天通道。
- **新文档 `LOCAL_CONNECT_PROTOCOL_V4.md`** 对帧封装格式（HELLO/manifest/chunk header 的 JSON 形状）描述得足够精确、且与代码逐字段核对一致，是给未来 iOS/HarmonyOS 实现者的真实可用参考。但它**没有**描述 `UserProfile` 本身的完整字段 schema（name/age/gender/prompts/media/blocks 等）——这部分协议细节仍然只存在于 `UserProfile.kt` 源码里，和原报告点名的 BLE/GATT 协议"只存在于 Kotlin 实现"是同一类缺口，只是换了个子系统。
- 结论：这轮协议层工作值得肯定，方向是对的（先把聊天/资料通道的协议显式化），但「跨平台真正可以开工」还差两块：(a) 实时音视频协议本身完全没有版本化/能力协商的起点；(b) 资料 JSON schema 和 BLE/GATT 协议一样，还没有脱离 Kotlin 源码变成独立规范文档。

---

## 2026-07-08 修复记录

对复核中列出的全部 11 项（P0×3、P1×4、P2×3，另加一条并入 P0 的 GATT 读回调兜底）逐条动手修复，`./gradlew.bat assembleDebug` 通过（仅剩一条与本次改动无关的 CameraX `setTargetResolution` deprecation 警告）。

| 项目 | 处理方式 | 位置 |
|---|---|---|
| 视频通话发送线程崩溃 | `sendLoop` 包 `try/catch`，`InterruptedException` 视为正常收尾信号而非异常 | `RealtimeVideoCall.kt` |
| BLE legacy 资料超 512B | `stripLegacyProfile` 去媒体后按字节预算逐步丢弃次要字段，最后对 `name` 做 UTF-8 硬截断兜底，保证结果 ≤480B | `BleHostAdvertiser.kt` |
| GATT 读回调无通用异常兜底 | 补 `catch (_: Throwable)` 并正确回 `GATT_FAILURE`，与写回调一致 | `BleHostAdvertiser.kt` |
| ProfileTransfer 分片丢失静默卡死 | 发送端按内容指纹缓存 payload，同一份资料重连后复用同一 `profileId`/字节；接收端保留同 `profileId` 的在传缓冲不再清零，`offset < 已缓冲` 视为重复安全忽略、`offset > 已缓冲` 才提示"分片丢失"而非静默丢弃 | `ChatSession.kt` |
| `writeProfileItemChunks` O(n²) 冗余哈希 | 每个媒体项只在循环外算一次 SHA-256，不再每片重算整项 | `ChatSession.kt` |
| ProfileCard 播放缓存文件未清理 | 统一放进 `profile-preview` 子目录，新增 `cleanupCache()`，在 `ChatActivity`/`ClientActivity`/`HostActivity` 的 `onDestroy()` 里调用；`MediaPlayer`/`VideoView` 补 `setOnErrorListener`，异常路径也会尝试删除已写入的临时文件 | `ProfileCard.kt` + 三个 Activity |
| 扫描按钮重新启用计时器过短 | 用可取消的 `Job` 追踪端口协商协程，新发起扫描时先取消旧的；固定的兜底重新启用计时器改为 6s，且只在协商协程已不在运行时才生效，不再和最长 4.4s 的协商窗口重叠 | `ClientActivity.kt` |
| 未知帧类型直接断连 | 改为读掉该帧的 payload 并跳过，只记录状态日志，不再抛异常断开连接 | `ChatSession.kt` |
| 实时语音/视频无端口协商失败兜底 | 复用 `ChatSession`/`SignalChannel` 已有的"协商端口 + 旧固定端口"双监听/双尝试模式：主机在两个候选端口各起一个监听线程，客户端依次尝试两个端口 | `RealtimeAudioCall.kt`、`RealtimeVideoCall.kt` |
| 文字审查零宽字符绕过 | `normalizeText` 新增按 Unicode `Cf`（格式字符）类别过滤，零宽空格/连接符/BOM 等会被剥离后再匹配词表 | `KeywordModerator.kt` |

**未处理、记录为已知限制**：同音字/异形字替换（如"薇信"代替"微信"）仍可绕过文字审查——这需要拼音归一化或同音词典之类的独立能力，不是字符过滤能解决的问题，留待后续评估是否值得为一个规则版审查器投入这个复杂度，或者直接等端侧 ASR/NLP 模型接入时一并解决。语音内容审查（`analyzeAudio`）仍只是字节数+容器魔数检查，未做真正的内容分析——这同样是"需要端侧模型"级别的工作，本轮未处理。

---

## 2026-07-08 第二轮实测反馈修复（视频播放 / 照片清晰度 / 视频通话卡顿）

双机实测暴露三个现象，逐一定位根因并修复，`assembleDebug` 通过。

| 现象 | 根因 | 修复 | 位置 |
|---|---|---|---|
| **视频消息无法播放** | 聊天视频用 `VideoView.setVideoPath(file.absolutePath)` 直接读 app 私有 cache 路径——部分 OEM 的 mediaserver 独立进程读不了私有文件；且上一轮我把 `ProfileCard` 预览临时文件挪到了 `profile-preview/` 子目录，而 `file_paths.xml` 只声明了 `profile-media/`，等于把 profile 视频预览的 FileProvider 也一起弄坏了 | `file_paths.xml` 改为暴露整个 cache 根目录；聊天视频播放改用 `FileProvider` 的 `content://` URI，并补 `setOnPreparedListener`/`setOnErrorListener`，播放失败会 toast 出真实错误码而不是静默失败 | `res/xml/file_paths.xml`、`ChatActivity.playVideoFile()` |
| **照片一直低清、加载不出高清** | `handleProfileChunk` 只在**所有**媒体项都收齐后才 `onProfile(full)`——而 manifest 里可能排着一个最大 64MB 的资料视频，照片被卡在它后面，整份传完前永远停留在低清预览 | 改为**每收齐一项就发一次渐进式 `onProfile`**：头像和照片一到就升到高清，不再等大视频；收齐后再发最终完整版。收齐的分片缓冲及时释放省内存 | `ChatSession.handleProfileChunk()` |
| **视频通话卡、debug 时不时闪"等待对方进入聊天"** | `ChatSession.hostLoop()` 无条件每 2.5s 播一次"等待对方进入聊天…"，即使早已连上、正在通话；`ChatActivity.onState` 又把它直接写进和视频窗口同层的状态栏，每 2.5s 覆盖一次实时通话统计并触发一次 relayout，既闪烁又顿画面 | `hostLoop` 仅在 `!connected` 时才播等待提示；`onState` 在通话进行中直接让位给通话统计不再覆盖 | `ChatSession.hostLoop()`、`ChatActivity.onState()` |

**诚实说明的局限**：
- 视频消息：若视频编码本身是设备不支持的格式，现在会弹出真实错误码（不再静默），但仍需换用可解码的格式——这不是路径问题能覆盖的。
- 照片渐进升级：已打开的资料卡对话框是一次性快照，不会实时刷新；但顶部头像和"下次点开"的资料卡都会是高清，符合"先粗后清"的渐进体验。加入前的 BLE/SignalChannel 预览（96px/180px）受限于预览通道本身，是另一条链路。
- 视频通话卡顿：闪烁和每 2.5s 的 relayout 顿挫已消除，观感会明显改善；但 MJPEG-over-TCP 的**固有延迟**（整帧 JPEG、TCP 队头阻塞）不是这轮能根治的，要真正低延迟仍需迁移到 H.264/WebRTC + RTP，属于架构级工作。

### 追加：资料页导入视频「本机无法播放」（第三轮反馈）

反馈澄清后定位到真正的断点：**资料编辑页导入的视频在本机根本没有播放入口**。`ProfileActivity.addMediaBlockRow` 对视频块只渲染了一张静态封面 + 文字标签 + 删除点，既没有 ▶ 按钮也没有点击播放——所以"点击画面或操作按钮"都没有反应（不是解码失败，是压根没接播放）。上一轮我改的是聊天消息的视频播放，没覆盖到资料编辑页这条路径。

修复：
- 把 `ProfileCard` 里那套基于 `FileProvider` 的视频播放抽成公开的 `ProfileCard.playVideoB64(activity, b64)`，资料编辑页直接复用同一条已验证可用的播放路径。
- 资料编辑页的视频块现在中间叠一个 ▶ 播放按钮，点封面或点按钮都能播；视频只存了封面（导入时超过 64MB 上限）时提示"未存完整视频"。
- **关键健壮性**：VideoView 内置解码器在很多国产 ROM 上支持的格式有限——现在播放出错时自动把同一个 `content://` URI 交给系统视频播放器（`ACTION_VIEW`），系统播放器能吃的格式远多于 VideoView。聊天视频消息播放同样加了这条回退。
- `ProfileActivity.onDestroy` 清理预览临时目录。

`assembleDebug` 通过。这样"导入后点画面/按钮都放不了"应当解决；即便个别视频编码 VideoView 仍解不了，也会自动转交系统播放器而不是静默失败。

### 追加：导入大视频 OOM 崩溃 + 本地压缩（第四轮反馈）

真机崩溃日志给出了确凿根因：
```
java.lang.OutOfMemoryError: Failed to allocate a 141914128 byte allocation ...
  at android.util.Base64.encodeToString(Base64.java:459)
```
根因：`readVideoIfSmall` 把整段视频读进内存再一次性 `Base64.encodeToString`。Java String 是 UTF-16（2 字节/字符），base64 又放大 ~1.33 倍，所以一段 64MB 的视频编码成 base64 字符串在内存里要 ~170MB，直接撑爆堆。此外这个 base64 串还要塞进 SharedPreferences、随资料传输，每一步都是几十 MB 的瞬时占用。

修复（按用户要求"本地压缩"）：
- 新增 `media/VideoTranscoder.kt`：MediaCodec 解码 → GL 降分辨率（长边 ≤480）→ H.264 编码（~1.5Mbps）→ MP4 muxer，音频轨直接拷贝。整段 `try/catch(Throwable)` 包裹，任何失败（编解码器不支持、OEM 的 EGL/GL 差异、输入损坏）都返回 false 而不是抛异常。
- 资料页导入视频改为**后台线程压缩 + 进度弹窗**（"正在压缩视频…"）：先抽封面帧，再把片子转码成小文件，然后只 base64 这个小文件。
- `MAX_PROFILE_VIDEO_BYTES` 从 64MB **降到 12MB**（base64 后 ~32MB 字符串，编码/解析/传输都在安全范围内）；压缩后仍超限，或压缩失败且原片本就太大，则只保留封面。
- 所有 base64 编码点（`readFileAsBase64`/`readVideoIfSmall`）都加了 `catch (OutOfMemoryError)`，彻底杜绝这条路径再崩溃。
- ▶ 播放按钮背景从 `#66000000` 降到 `#22000000` 并叠加 `alpha=0.55`，更透明。

**诚实说明**：这个转码器是标准的 MediaCodec+GL 管线，但我无法在你的真机（小米/红米）上实测——如果某台设备的 GL/编解码栈有兼容问题，转码会失败并**自动回退到"仅封面"**（不会崩溃）。装新包后请试：进「我的主页」导入一段视频，应看到"正在压缩视频…"进度，完成后点 ▶ 能播。如果压缩失败只存了封面，告诉我它是转码失败还是仍超 12MB，我再针对性调参（分辨率/码率/上限）。长期最稳的做法仍是把视频移出 base64-in-JSON、改用 `FILE_CHUNK` 流式传输，那是更大的重构。

---

## 2026-07-08 架构重构：资料照片/视频改为文件存储 + FILE_CHUNK 流式传输

按用户决策落地了上面提到的"更大的重构"——把资料媒体（照片+视频）彻底移出 base64-in-JSON。`assembleDebug` 通过。

**核心变化**：
- 资料媒体不再内联 base64，改为**文件**：本机媒体存 `filesDir/profile-media/<mediaId>`（持久），资料 JSON 只保留描述符（`mediaId/mime/size/sha256` + 一张 ~240px 内联缩略图）。
- 传输统一走已有的 `FILE_CHUNK`（64KB 流式、sha256 校验、断点续传），header 加 `purpose="profile"` + `mediaId` 区分资料媒体与聊天媒体；`PROFILE_CHUNK` 帧退役。
- 接收端先显示 shell（缩略图占位），每个媒体文件流完就 `onProfileMedia(mediaId, file)` 把对方资料对应槽的路径补上、刷新资料卡——**先粗后清渐进升级**天然实现。
- 画质放宽：照片存全分辨率（封顶 1600px），视频转码放宽到 720p / 4Mbps（不再为内存妥协）。
- 旧版内联 base64 资料在加载时**一次性迁移**成文件，不丢数据；保存时 `ProfileMediaStore.gc` 清理孤儿文件。
- 播放统一走 `ProfileCard.playVideoFile(file)`（FileProvider content URI + 系统播放器回退）；`file_paths.xml` 增加 `files-path` 暴露 `profile-media/`。

**涉及文件**：新增 `model/ProfileMediaStore.kt`、`media/VideoTranscoder.kt`；改 `model/UserProfile.kt`（ProfileMedia 描述符化 + 迁移 + gc）、`ProfileActivity.kt`（导入写文件/文件渲染）、`chat/ChatSession.kt`（sendProfile 走 FILE_CHUNK、handleFileChunk 按 purpose 分流、新增 `onProfileMedia`）、`chat/ProfileCard.kt`、`chat/ChatActivity.kt`；删除 `chat/ProfileTransfer.kt`。

**收益**：导入大视频不再 OOM（不再有 base64 巨串）；照片可存全清晰度并渐进升级；信令通道和聊天通道都不再被大 base64 撑爆。

**待真机验证**：两台机连上后，对方资料卡应先显示缩略图、随传输完成升级为高清照片/可播放视频；本机重启资料仍在（filesDir 持久 + 迁移）；删媒体后 gc 无孤儿。**Phase 2（视频禁用开关）尚未做**，按约定在本阶段真机验证稳定后再加。

---

## 2026-07-08 第三轮：实测反馈修复 + 全库复查（为下一轮优化定基线）

### 本轮实测反馈修复

| 反馈 | 根因 | 修复 |
|---|---|---|
| 确认界面照片糊（Wi-Fi 前后都糊） | Wi-Fi 后的邀请弹窗走 SignalChannel，发的仍是 96px/180px 的 `toPreviewJson()`；媒体文件化后完整 `toJson()` 已是有界 shell，没理由不用 | SignalChannel 两端 `profileProvider` 改发 `toJson()`（768px 头像 + 220px 缩略图）；BLE 预览（受 480B 分片读速限制）适度提升：头像 96→128px/q58、媒体缩略图 180→220px/q64 |
| 视频压缩后太糊 | 之前固定 720p/4Mbps | 导入时弹画质选择：高清 1080p/8Mbps · 标准 720p/4Mbps · 流畅 480p/2Mbps |

### 复查后立即修复的问题（两路并行扫描发现）

| 级别 | 问题 | 修复 |
|---|---|---|
| **HIGH** | **重连后对方照片永久退回模糊缩略图**：重连时 shell 重发把已补上 `localPath` 的 `peerProfile` 整体覆盖，而 `completedIncomingFiles` 去重路径只回 ACK 不再触发 `onProfileMedia`，高清路径永远丢失。Wi-Fi Direct 频繁掉线，极易复现 | `ChatActivity.onProfile` 现在把旧 profile 中已解析的 `localPath` 按 `mediaId` 合并进新 shell |
| MEDIUM | 资料卡在 UI 线程无采样解码全尺寸照片（1600px ≈ 10MB/张 ×6 张 → 卡顿/低内存 OOM） | `ProfileCard.decodeSampledFile()`（按目标尺寸 inSampleSize），聊天页头像同样改为采样解码 |
| LOW-MED | 旧资料迁移：`load()` 可被主线程与信令线程并发触发双迁移；且 legacy JSON 的 media/blocks 双数组导致同一照片被迁移成两个文件、对端看到重复照片 | `ProfileStore.load/save` 加 `@Synchronized`；迁移按 base64 内容去重（同一内容只生成一个 mediaId） |
| LOW | `VideoTranscoder` 在 `finally` 跑 `muxer.stop()` 之前就检查输出文件长度，极短片可能被误判失败 | 成功判定移到 try/finally 之后（moov 已写入） |

### 死代码清理（PROFILE_CHUNK 路径退役的遗留）

`ChatProtocol.TYPE_PROFILE_CHUNK` 常量（保留"字节 8 勿复用"注释）、HELLO 里的 `profile_manifest` 能力位、`UserProfile.toNearbyProfileJson()` + `AVATAR_PREVIEW_MAX_SIDE`、`ProfileCard.renderMedia/renderPrompts` 死包装、双语言 5 条孤儿字符串（`chat_profile_chunks_waiting/chunk_progress/chunks_done/checksum_failed/chunk_gap`）——全部移除。

### 文档过时项修正

- `VERSION_4_PLAN.md`：64MB 负载上限 ×2 处 → 256MB；M3.2 的"UDP 1000B 分片/学习地址回发/240x180"叙述标注为已被 TCP 重写取代；"analyzeImage 恒返回 OK"标注为历史状态（现为肤色启发式）
- `LOCAL_CONNECT_PROTOCOL_V4.md`：删除不存在的 `lcManifest` 字段引用；Signal Channel 一节改为"发送有界完整 shell"（与代码一致）；`profile_manifest` 标注已移除
- `CROSS_PLATFORM_COMMUNICATION_PLAN.md`：媒体传输现状描述更新；另新增完整的"2026-07-08 跨平台交互方案"章节（Android⇄iOS/HarmonyOS 分层交互设计、QR 兜底、建设顺序）
- `VERSION_4_SESSION_SUMMARY.md`：profile-specific chunk 描述更新为 FILE_CHUNK(purpose=profile) 现状
- 代码注释：`VideoTranscoder` KDoc（不再"为 base64 压缩"）、`UserProfile` 头像 512→768px、`ChatActivity` analyzeImage 注释、`ChatProtocol` KDoc

### 复查后仍然 OPEN 的事项（下一轮优化清单）

| 优先级 | 事项 | 位置/说明 |
|---|---|---|
| P1 | **单发送队列阻塞控制帧**：`sendProfile` 在单线程 sendExecutor 里串行流完所有媒体文件，1080p 大视频（~30MB）期间文字消息、CALL_ACCEPT/BYE 都排在其后，通话接听可能"冻结"数秒。媒体文件化让旧问题被放大 | `ChatSession.kt` 单 writer + FIFO；方向：控制帧独立通道或分块级优先级交织 |
| P1 | 实时音视频仍无 HELLO/版本协商，仍是私有 TCP 帧 | 跨平台 WebRTC 里程碑一并解决（见 CROSS_PLATFORM 计划） |
| P2 | `analyzeAudio` 仍是字节数+魔数检查；同音字绕过仍未处理 | 待端侧 ASR/NLP |
| P2 | 会话缓存仅优雅 onDestroy 清理，无启动孤儿清扫；资料/媒体持久化与"退出即焚"的表述差距在媒体文件化后更大 | 需产品层定义"退出即焚"边界 |
| P2 | 编辑器导入媒体后不保存直接退出 → 孤儿文件滞留到下次 Save 的 gc | `ProfileMediaStore` 可加启动期孤儿清扫 |
| P2 | gc 以"单一 profile 的 id 集合"为准全局删除，未来任何独立引用 profile-media 的功能都会被误删 | 设计约束，需文档化 |

`assembleDebug` 通过。跨平台交互方案见 `CROSS_PLATFORM_COMMUNICATION_PLAN.md`（2026-07-08 章节）；UI 重设计计划见新文件 `UI_REDESIGN_PLAN.md`。
