# LocalConnect Version 4 Plan — 近场约会 App 雏形

## 产品定位

在 V3 验证成功的"无路由器双机直连"链路上，构建 dating app 的核心体验：
附近的人 → 查看资料 → 建立私密直连 → 文字/语音/视频交流。
所有数据只在两台设备间传输，不经过任何服务器 —— 隐私即卖点。

## 分层架构

| 层 | 方案 | 状态 |
|---|---|---|
| 传输层 | Wi-Fi Direct 群组（2.4GHz 锁频）+ legacy WPA2 加入 + TCP | ✅ V3 已验证 |
| 发现层 | BLE 广播/扫描（"附近的人"列表数据源）+ GATT 加密凭据交换 | ✅ M2 已实现 |
| 会话层 | 聊天协议（TCP 45680，帧格式见下） | 🔨 M1 本次实现 |
| 安全层 | ContentModerator 审查管线（当前 Noop，未来端侧模型） | 🔨 M1 接入通路 |
| 媒体层 | 语音/视频消息（文件传输）；UDP 实时语音 + MJPEG 实时视频 | ✅ M3 MVP 已实现 |

## 里程碑

### M1（✅ 已实现）：资料 + 消息聊天
- 个人主页：昵称、年龄、性别、emoji 头像、简介、兴趣标签，存本地 SharedPreferences
- 连接建立后双方自动交换资料，聊天页顶部显示对方资料卡（dating app 风格）
- 文字消息：即时收发
- 语音消息：按住录音（AAC/m4a），松开发送，点击播放
- 视频消息：调系统相机拍 15 秒内短片（低画质控制体积），传输后点击播放
- 所有**收到的文字**先过 `ContentModerator.analyzeText()` 再渲染 —— 审查管线从第一天就是消息通路的一部分，后续换端侧模型即可

#### M1 代码结构

| 文件 | 职责 |
|---|---|
| `model/UserProfile.kt` | 资料数据类 + JSON 序列化 + `ProfileStore`（SharedPreferences 持久化） |
| `ProfileActivity.kt` + `activity_profile.xml` | 主页编辑页（首页「我的主页」进入） |
| `chat/ChatProtocol.kt` | 端口 45680、帧类型常量、64MB 负载上限 |
| `chat/ChatSession.kt` | 双工 TCP 会话：主机监听 / 客户端 15 次重试连接；大文件 64KB 分块流式读写；单线程发送队列 |
| `chat/ChatMessage.kt` | 消息 UI 模型（IN / OUT / SYSTEM 三种方向） |
| `chat/MessageAdapter.kt` + `item_message.xml` | RecyclerView 气泡（左右对齐、系统消息居中灰字） |
| `chat/ChatActivity.kt` + `activity_chat.xml` | 聊天页：资料卡、消息流、输入栏（🎤 按住录音 / 📹 系统相机 / 发送）、MediaPlayer/VideoView 播放、审查管线接入点 |

入口接线：
- `MainActivity` → 「我的主页」按钮 → `ProfileActivity`
- `HostActivity` → 「💬 进入聊天」→ `ChatActivity(mode=host)`，监听 45680
- `ClientActivity` → 「💬 进入聊天」→ `ChatActivity(mode=client, hostIp)`，要求 IP 框已有地址
- Manifest 新增：`RECORD_AUDIO` 权限、两个 Activity（聊天页 `adjustResize`）

#### M1 双机使用流程

1. 双方先在首页填写「我的主页」（昵称必填，否则聊天页会要求返回补填）
2. 建立连接：主机 Start 建群（锁 2.4GHz）→ 客户端「备用：直接加入主机群组」→ IP 框自动填入 `192.168.49.1`
3. **主机先点「进入聊天」**（开始监听），客户端再点 —— 客户端带 15 秒重试，顺序颠倒也能连上
4. 连接建立 → 自动互换资料 → 顶部资料卡出现 → 开聊
5. 语音：按住 🎤 说话松开发送（<0.6s 丢弃）；视频：📹 拍摄 ≤15s 低画质短片，发送中/完成状态会更新在气泡上

#### M1.1 实测反馈修复（2026-07-07）

双机实测暴露的四个问题及处置：

1. **"对方是否已进入聊天"状态不清晰** → 重写会话循环：客户端状态行显示重试计数
   （"对方还没进入聊天页，等待中… (x/15)"），连不上/断开都**持续自动重连**；
   主机在对方离开后自动回到"等待下一次进入"；连接建立时显式提示"✅ 对方已进入"
2. **资料不能放照片** → 「我的主页」支持相册选照片（SAF 选取，无需存储权限），
   压缩到最长边 512px JPEG(80) 后以 base64 存入资料 JSON（约 30-80KB），
   随 PROFILE 帧直连交换；聊天资料卡优先显示照片，无照片回退 emoji
3. **语音缺少无输入检测** → 录音期间每 200ms 采样 `getMaxAmplitude()`，
   全程最大振幅 < 1500（正常说话 >3000）判定为无语音输入，丢弃不发送并提示。
   **语音转文字**：国内 ROM 普遍没有系统级识别服务（`SpeechRecognizer` 不可用），
   需要捆绑端侧 ASR 模型（候选 sherpa-onnx / whisper tiny int8），与 M4 步骤 3 的
   审查用 ASR 是同一个组件，合并到该步骤实现，转写结果同时用于气泡展示和审查
4. **视频发送失败** → 根因：国产相机忽略 `EXTRA_VIDEO_QUALITY/DURATION_LIMIT`
   参数录出大文件，撞上协议 64MB 上限。修复：上限提高到 256MB（收发本就是 64KB
   流式，不占内存）、发送进度百分比实时更新在气泡上、失败原因（如"文件过大 xMB"）
   显示在气泡、未连接时点 📹 直接拦截提示。
   **视频通话**（非视频消息）属 M3 范围，见 M3 设计

#### M1.2 实测反馈修复（2026-07-07 第二轮）

1. **扫描到对方后无法查看其 profile** → BLE GATT 新增资料特征 `PROFILE_CHAR_UUID`：
   主机把资料预览（`UserProfile.toPreviewJson()`，含 128px 缩略图 ≈ 3-6KB）挂到 GATT。
   客户端点选某人 → 一次 GATT 会话依次读回资料预览 + 入群凭据（`BleScanner.fetchHost`）→
   弹出资料卡对话框（头像/昵称·年龄/性别·兴趣·信号/简介）→「加入并聊天」才用已取回的
   凭据入群。即"点一下先看资料再决定加不加"，替代原来的"点一下直接入群"
2. **一方进聊天另一方不知情** → 新增 Activity 级常驻信令通道 `SignalChannel`（TCP 45681，
   与聊天 45680 并存）：Wi-Fi 群组建立后双方保持一条长连接（主机监听/客户端带重连）。
   任一方点「进入聊天」时发 `ENTER_CHAT`，对方若在主机/客户端页前台，弹出
   "💬 对方已进入聊天，是否现在进入？"[进入][稍后]。已在聊天页（本页非前台）则忽略，
   由聊天页自身的自动重连接管。端口占用：45678 发现 / 45679 测速 / 45680 聊天 / 45681 信令

#### M1.3 实测反馈修复（2026-07-07 第三轮）

1. **主机看不到对方(客户端)的 profile** → `SignalChannel` 升级为**双向资料交换**：
   连接建立即互发 `PROFILE|<json>`（走 Wi-Fi，带完整头像）。主机收到后在日志显示
   "有人加入群组：<名字>"，并在"对方已进入聊天"邀请弹窗里展示对方资料卡（头像/昵称/简介）。
   资料卡渲染抽成 `chat/ProfileCard.kt` 复用（加入预览 + 进聊天邀请）
2. **客户端看主机资料显示"未知用户"** → 根因是 BLE GATT 服务端一次性返回全部字节，
   大资料（含头像缩略图）超过单个 ATT 响应上限被截断 → JSON 解析失败落入
   `fromJson` 的"未知用户"兜底。修复：服务端按协商 MTU 正确切块（read-long 逐块返回）、
   客户端 MTU 提到 517、缩略图降到 96px、两端加字节数诊断日志
3. **聊天加图片 + 端侧涉黄审查** → 聊天新增 📷 图片消息（`TYPE_IMAGE`，相册选取→压到
   1280px JPEG→发送；气泡内缩略图，点击全屏查看）。**收到的图片先过
   `ContentModerator.analyzeImage()` 再渲染**：判定非 OK 则打码（马赛克缩略图 +
   "⚠️ 敏感图片已打码 点击查看"），点击才显示原图。当前 `KeywordModerator.analyzeImage`
   恒返回 OK（占位接口），接入端侧 NSFW 模型（M4 步骤 2）后管线无需改动即自动生效

M4 步骤 2 状态更新：图片审查**管线已就位并在收图路径上真实调用**，只差替换为
真实端侧 NSFW 模型（候选 TFLite NSFW / MediaPipe ImageClassifier）。

#### M1.4 实测反馈修复（2026-07-07 第四轮）

同样的两个症状（客户端"未知用户"、主机不弹进入提示），这轮定位到硬根因：

1. **客户端"未知用户"的真正根因：ATT 512 字节硬上限**。蓝牙 ATT 协议规定单个 GATT
   特征值最大 512 字节（Android 底层 GATT_MAX_ATTR_LEN 强制），带头像缩略图的资料
   JSON 好几 KB，无论怎么调 MTU/分块都不可能读完 → 永远截断 → 解析失败落入
   "未知用户"兜底。M1.3 的 MTU 分块修复方向本身就是错的。
   **修复**：第一版先把 BLE 预览改为纯文字，照片入群后经信令通道走 Wi-Fi。后续 M2.1
   又补上 BLE 分片资料预览：加入前可读取 96px 头像缩略图，完整 512px 照片仍然只在入群后走 Wi-Fi。
2. **主机不弹"对方已进入"的真正根因：ENTER_CHAT 信号被静默丢弃**。信令通道建立
   需要 1-2 秒，客户端"加入并聊天"后立刻点"进入聊天"时通道尚未就绪，
   `sendEnterChat` 发现没连接就直接丢弃（仅提示一行）。上一轮能弹是时序碰巧。
   **修复**：信号排队——未连上时置 pending 标记，通道一连上（含每次重连）自动补发；
   弹窗侧同样排队——本页不在前台时记下，onResume 时补弹。
   另外：双端连接成功都会打日志（主机"信令通道已连接（对方已入群）"/客户端
   "信令通道已连接主机"），下轮测试可直接观察通道状态
3. 附带修复：主机资料改为动态读取（`profileProvider`），且回到主机页时自动用最新
   资料重挂 BLE 载荷——"先 Start 后填资料"不再导致广播旧资料

#### M1 已知限制

- 聊天为 1 对 1 单连接；主机退出聊天页即断开，重进重连
- 记录只存内存与缓存目录，退出即焚（隐私定位，持久化留待产品决策）
- 语音/视频消息仍为整文件传输后播放；实时语音走 UDP 45682，实时视频走 UDP 45683
- 收到的语音/图片/视频都进入 `ContentModerator` 管线；语音 ASR 仍待端侧模型接入

### M2（✅ 已实现）：BLE 发现层

**目标**：客户端在建立任何连接之前就能看到"附近的人"列表（昵称 + BLE RSSI 距离感），
点选即自动入群——彻底替代不可靠的 P2P `discoverPeers` 和写死凭据的加入方式。

#### 设计

- **广播（主机）**：`BluetoothLeAdvertiser`，AdvertiseData 只携带 128-bit SERVICE_UUID
  （31 字节预算所限）；ScanResponse 的 ServiceData 携带昵称（UTF-8，安全截断到 ≤18 字节）
- **凭据交换**：主机开 `BluetoothGattServer`，只读特征 CRED_CHAR 返回 JSON
  `{ssid, pass, ip, name}`——凭据取自 `requestGroupInfo()` 的**真实群组信息**，
  与建群方式（config/legacy）解耦
- **客户端**：`ScanFilter` 按 SERVICE_UUID 过滤（不会扫到无关蓝牙设备）→
  列表按 MAC 去重展示 → 点选 → `connectGatt` → `requestMtu(256)`（默认 MTU 23 装不下
  凭据 JSON）→ 读特征 → `WifiNetworkSpecifier` 加入 → 自动填 IP
- UUID：SERVICE `c0de0001-1c0a-4b5e-9d2a-3c4d5e6f7a8b`、CRED `c0de0002-…`（见 `ble/BleConstants.kt`）

#### 分步执行

- [x] 步骤 1（本次）：BLE 广播 / 扫描 / GATT 凭据交换全链路，凭据暂为固定值——
  先验证管线本身，同时保留"备用加入"按钮作为回退
- [x] 步骤 2：切换每会话随机凭据；`WifiDirectTransport` 每次主机启动生成一次性 SSID/passphrase，
  `GroupJoiner` 必须使用 BLE 读取到的凭据加入，固定凭据回退已移除
- [x] 步骤 3：GATT 层配对确认码 / 应用层 ECDH；客户端写入临时公钥，主机返回 AES-GCM 加密凭据，
  双端显示/记录同一 6 位确认码
- [x] 步骤 4：列表按 RSSI 实时排序、BLE 昵称预算内带头像 emoji、再次点击扫描即刷新

#### M2.1 实测反馈修复（2026-07-07）

1. **客户端首次连到主机时，邀请弹窗头像显示 filler** → 根因是 `ENTER_CHAT` 可能先于完整 Wi-Fi profile 到达，
   弹窗用空资料先渲染。修复：主/客两端收到进入聊天信号后先等待完整 `PROFILE|<json>`；若 profile 随后到达，
   已显示弹窗会自动刷新，确保头像照片优先于 emoji/filler。
2. **加入前资料卡仍显示笑脸而不是主机照片** → 这是 BLE 预览弹窗，不会经过 Wi-Fi 信令。修复：
   `PROFILE_CHAR` 保持 <512B 纯文字兼容路径，新增 `PROFILE_CHUNK_OFFSET_CHAR_UUID` +
   `PROFILE_CHUNK_CHAR_UUID`，客户端按 480B 分片拼回含 96px 头像缩略图的 preview JSON 后再显示资料卡。

#### 已知风险

- 少数老设备不支持 BLE 外围广播（`bluetoothLeAdvertiser == null`，已有降级提示）
- 个别 ROM 拒绝 MTU 协商导致凭据 JSON 截断（后续用 GATT 分段读兜底）
- 蓝牙必须双端开启——UI 已加提示

### M3（🔨 实时语音已实现）：实时语音/视频通话

**端口**：TCP 45680 聊天内通话信令 · UDP 45682 语音 · UDP 45683 视频

#### M3.1（✅ 已实现）：实时语音 MVP

- 聊天 TCP 45680 新增 `CALL_SIGNAL` 帧：`CALL_INVITE_AUDIO / CALL_INVITE_VIDEO / CALL_ACCEPT_* / CALL_REJECT / CALL_BYE`
- 媒体走 UDP 45682，16kHz mono PCM16，20ms 一包，包头含 seq/timestamp
- `RealtimeAudioCall` 使用 `AudioRecord(VOICE_COMMUNICATION)` + `AudioTrack`，启用系统 AEC/NS（可用时）
- 聊天页新增「实时语音」按钮：发起、接听、拒绝、挂断均可用

#### M3.2（✅ MVP 已实现）：实时视频流

- 聊天页「视频通话」按钮支持发起、接听、拒绝、挂断
- CameraX `ImageAnalysis` 采集 320x240 前摄帧，JPEG(45) 压缩后按 1000B UDP 分片，经 45683 发送
- 远端按 frameId/chunkIndex 重组后实时显示，本地小窗显示当前采集帧
- 当前是 MJPEG MVP，便于快速验证直连带宽/延迟；后续可替换为下方 H.264/MediaCodec 设计以降低码率
- 2026-07-07 实测修复：主机→客户端单向不通时，视频 UDP 改为学习收到包的真实 `address:port` 后回发；同时降到 240x180/JPEG(32)/约 4.5fps 减少卡顿

- **信令帧**：CALL_INVITE / ACCEPT / REJECT / BYE / BITRATE_HINT
- **语音链路**：AudioRecord（VOICE_COMMUNICATION 音源，48kHz 单声道）→ MediaCodec AAC
  32kbps → 自定帧头（seq + timestamp）→ UDP → 50–100ms 抖动缓冲 → 解码 → AudioTrack；
  回声消除用系统 `AcousticEchoCanceler`
- **视频链路**：CameraX → Surface 直入 MediaCodec H.264 baseline → 分片 ≤1200B UDP 包 →
  组帧 + 丢帧策略（P 帧丢弃直到下一 I 帧）→ 解码渲染 SurfaceView；关键帧间隔 2s
- **码率自适应**（档位直接使用 V3 实测的 RSSI↔吞吐 数据校准）：

| 客户端 RSSI | 档位 |
|---|---|
| ≥ -60 dBm | 1080p / 4 Mbps |
| -60 ~ -72 | 720p / 2 Mbps |
| -72 ~ -80 | 360p / 800 kbps |
| < -80 | 关视频，纯语音 |

- **备选**：集成 WebRTC（约 +15MB 体积，换成熟的拥塞控制/抖动缓冲/AEC）；
  MVP 先自研管线验证直连带宽，效果不达标再换
- **验收标准**：1 米距离 720p 通话端到端延迟 < 250ms；5% 丢包下画面仍可用

### M4（🔨 规则版已落地）：安全与审查落地

- [x] 步骤 0（本次）：`KeywordModerator` 规则基线——本地词表命中分级
  SUSPICIOUS（消息加 ⚠️ 前缀展示）/ BLOCK（拦截并显示系统提示），
  让 ChatActivity 审查管线的三种 Verdict 从第一天起就有真实的 UI 表现
- [x] 步骤 1a：规则版严格模式文本分类（骚扰/辱骂/性骚扰/导流联系方式），后续替换为 MediaPipe/TFLite 模型
  - 2026-07-07 反馈修复：补充“奶子/乳房/奶头/胸部”等性骚扰词，且发出文本也先过本地审核
- [x] 步骤 2a：图片启发式 NSFW baseline + 视频 0%/50%/90% 抽帧复用图片审核；
  收到媒体**先分析后渲染**，命中图片先马赛克，视频先显示 ⚠️ 提示
- [ ] 步骤 2b：替换真实端侧 NSFW 模型（TFLite NSFW / MediaPipe ImageClassifier）
- [x] 步骤 3a：语音消息已进入 `analyzeAudio()` 审核入口并在 UI 表现 verdict
- [ ] 步骤 3b：语音消息 → 端侧 ASR（sherpa-onnx / whisper tiny int8 优先）→ 文本审查
- [x] 步骤 4：陌生人首次会话默认"严格模式"，聊天页可对当前会话放宽/开启

**延迟预算**：文本 < 30ms / 条，图片 < 300ms / 张，视频抽帧 1 fps 异步

## 聊天协议（TCP 45680）

帧格式：`[1B 类型][4B 负载长度][负载]`

| 类型 | 值 | 负载 |
|---|---|---|
| PROFILE | 1 | UTF-8 JSON（name/age/gender/emoji/bio/interests） |
| TEXT | 2 | UTF-8 文本 |
| VOICE | 3 | 4B 时长(ms) + m4a 文件字节 |
| VIDEO | 4 | mp4 文件字节 |
| IMAGE | 5 | jpg 文件字节 |
| CALL_SIGNAL | 6 | UTF-8 通话信令 |

主机监听 45680（与测速 45679 并存），客户端带重试连接（对方可能晚进聊天页）。
大文件按 64KB 分块流式读写，负载上限 64MB。断连（EOF）→ 界面提示对方已离开。

## 已知取舍

- M1 的视频用系统相机 Intent（零权限、零依赖），画质/时长受限 —— M3 换 CameraX
- 资料/聊天记录只存内存与缓存目录，退出即焚 —— 符合"私密"定位，持久化留待产品决策
- 固定群组凭据已在 M2 替换为每会话随机凭据；客户端必须通过 BLE 加密凭据加入
