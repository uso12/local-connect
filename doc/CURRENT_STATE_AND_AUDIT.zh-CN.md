[English](CURRENT_STATE_AND_AUDIT.md) | **简体中文**

# Local Connect 当前状态与合并审计

> **文档状态：CURRENT / 当前项目事实与 backlog 的首要依据。**
> **固定时间：2026-07-15（America/Chicago）。**
> **合并来源：** 2026-07-15 11:52 AM 的初步结论、11:53 AM 的旧审计回答，以及完整审读相关开发会话记录后重新核实代码所得的最近审计。
> **2026-07-16 增量更新：** 回写两轮独立复审确认的修正项——仓库计数口径、Profile base64 边界、20 秒 re-arm 原因、SignalChannel/ECDH 工作量口径、peerId 轮换 backlog、发布工程实际缺口；协议文档 HELLO 示例已同步修复。
> **2026-07-16 Phase 0 执行更新：** 原始脏工作树已固定为 `backup/pre-phase0-20260716` / `e54d79d`，并在 `phase0/recoverable-baseline` 按 Pairing/Security、Profile/Media、UI、Presence、Docs/Tests 拆分；每个分类提交均独立执行 assemble/lint/unit gate。提交映射、恢复命令与 `NO-SOURCE` 说明见 [PHASE0_BASELINE.md](PHASE0_BASELINE.zh-CN.md)。
> **2026-07-16 Phase 1 防御更新：** `phase1/protocol-defense` 已实现按帧类型上限、SignalChannel 有界 UTF-8 行读取、HELLO/Profile/File JSON schema 与深度/字段/字符串限制、分块 offset/total/metadata 校验，以及图片/音频 moderation 文件采样读取；新增 18 个 JVM tests。尚未经过两机矩阵，不把本更新视为 N1–N8 验收。
> **2026-07-16 Phase 1 BLE 生命周期更新：** `phase1/ble-lifecycle-lint` / `e571d18` 已加入进程级单扫描租约，把 20 秒无条件 advertiser 重建改为启动失败/超时或完整 Profile GATT 会话结束后的一次性恢复，并将 Android lint 从 161 warnings 清到 0；当前共 30 个 JVM tests。缓存扫描事件流、Bluetooth 状态恢复及 N1–N8 两机验收仍未完成，详见 [PHASE1_BLE_LIFECYCLE_LINT.md](PHASE1_BLE_LIFECYCLE_LINT.zh-CN.md)。
> **2026-07-16 Phase 2 代码更新：** `phase2/core-ui` / `0941a8b` 已实现样例级 Peer Profile、Owner preview/自适应媒体网格、Radar selected card/`+N`、紧凑 Chat header/composer/连接 banner、真实 Voice amplitude metadata/waveform 和统一 Diagnostics；clean gate 为 41 tests、lint 0/0。K70/Mi10 逐屏截图与真机交互验收仍待完成，详见 [PHASE2_CORE_UI.md](PHASE2_CORE_UI.zh-CN.md)。
> **2026-07-18 最小双机回归与 ACK 修复：** 用户确认已在现有 K70 Ultra + Mi 10 上完成本轮最小双机回归（N1–N3、N7–N8）；本次没有逐轮日志/截图归档，因此不扩大表述为完整 N1–N8 或重复 5 次验收。随后修复 `ChatSession` 的 early ACK/NACK 竞态：成功 ACK 不再以 nullable map value 表示，并新增成功/失败提前到达测试。
> **2026-07-19 AI MVP 验证与语言修复：** K70 已完成一次真实 provider 生成、取消字段不覆盖和应用但不保存后重启恢复；随后把输出语言从“模型猜 notes 语言”改为严格 `output_language=en|zh-Hans`，来源为当前 App/系统语言，并更新同意文案。当前 Android 67 个 JVM tests 与网关 6 个 Python tests 通过；Mi 10 真实生成、两机交叉语言与完整 A1–A5 仍待验收。运行边界见 [AI_GATEWAY_SETUP.md](AI_GATEWAY_SETUP.zh-CN.md)。
> **已完成：** 相关 session 全量盘点与去重、当前代码复核、Mac 构建/Lint 刷新、文档归档；产品代码已具备 BLE presence + scan、按需 Wi-Fi Direct、stable peerId、Radar/Profile/Chat/媒体 MVP，以及可构建的安全 AI 网关/Profile Studio MVP。
> **未完成：** 完整 N1–N8 留证与重复 5 次门禁、稳定 BLE 状态机、请求持久化、会话身份认证与全链路加密、Phase 2 真机截图验收、AI 中英文双机验收、生产 AI gateway、CI 实际运行记录、生产级实时音视频。
> **已舍弃或暂停：** 旧固定 host/client 普通用户流程、预先创建 Wi‑Fi Direct 群、`startDualPresence`、name 作为身份、Profile 大媒体 base64/大 BLE、PROFILE_CHUNK、UDP 实时音视频、Tinder 单人卡片栈、当前阶段的 iOS/HarmonyOS 实施。具体起始时间见本文“已舍弃与暂停”。

## 1. 本文如何处理两份回答的差异

11:52–11:53 AM 的回答是一次有价值但不完整的代码审计。当时还没有读完所有相关开发会话记录，也没有成功刷新当天构建数据，因此其中一些判断后来被当前工作树修正。

完整会话审读覆盖：

- 10+ 个相关主/子开发会话和 1 份双机 logcat。
- 迁移前后的历史会话记录目录均检查并去重。
- TRADE、Sifi-images、Tauri 等无关记录已按路径和内容排除。

采用规则：

1. 当前源码和 2026-07-15 构建结果优先于旧回答。
2. 真实两机日志优先于“build passed”或会话中的“已修复”自述。
3. 尚未按 [HARDWARE_TEST_MATRIX.md](HARDWARE_TEST_MATRIX.zh-CN.md) 跑过的功能，只能标记为“代码存在/待真机验证”，不能标记为“验收完成”。

### 11:52 审计条目的当前结论

| 11:52 审计主题 | 2026-07-15 当前状态 | 修正说明 |
| --- | --- | --- |
| Stable peer identity | 部分完成 | 已有持久随机 `peerId`，Radar 和 crossed-tap 主路径使用精确 ID；legacy peer 仍有 nickname substring fallback |
| Consent/credential binding | 部分完成 | 已有 request nonce、一次性授权、120 秒时效和 BLE ECDH/AES-GCM；尚未绑定完整 transcript/peer key，TCP session 未认证 |
| Presence lifecycle | 部分完成 | 已成为前台服务并移除 20 秒无条件重建；现按启动失败/超时或完整 Profile GATT 会话结束恢复一次，已有单扫描租约，但仍缺缓存事件流、Bluetooth 状态恢复与两机稳定性验收 |
| Connection recovery | 部分完成 | direct flow 有 token/watchdog/90 秒预算；尚无统一状态机、持久请求和完整可取消错误模型 |
| Image safety/EXIF/zoom | 代码层面大部分完成 | 已 bounds-first 采样、AndroidX ExifInterface、fit-center/缩放和 accessibility click；仍缺两机回归/显式无障碍 close 控件 |
| Radar 6–8 人、稳定位置、fallback | 代码完成，待真机 | selected card、按人 loading/failure/retry 和 `+N` 已实现；两机无法自然制造 9 人场景，仍缺渲染 fixture/截图 |
| Peer/Profile visual parity | 代码完成，待真机 | 已有 hero/chips/prompt/media 内容流、渐进状态、Owner preview 和按容器宽度网格；仍缺 K70/Mi10 截图验收 |
| Voice playback | 大部分完成 | 暂停/继续/进度/重播与真实 recorder amplitude waveform 已有；仍缺 scrub、倍速、audio focus/route 与录音锁定反馈 |
| Diagnostics consolidation | 代码完成，待真机 | 设置直达统一控制台，含传输 selector、live link、capability、records、安全 export、version/Git/device；真实测试记录仍待两机验证 |
| Lint gate | 已清零 | `e571d18` 的全新报告为 0 errors / 0 warnings；依赖版本检查有 Phase 4 显式策略，adaptive-icon 例外按路径限定 |
| Automated tests/CI | 部分完成 | 当前 67 个 JVM tests（含 protocol/bounds/schema/profile/lifecycle/UI policy/waveform/diagnostics export/ACK/AI policy+schema+ledger+output language）及 6 个网关 Python tests；仍无 instrumentation tests 和 CI 实际运行记录 |
| Source-control cleanup | 已固定基线 | Phase 0 已用备份分支和分类 commits 固定原脏树；当前 Phase 2 工作在 `phase2/core-ui`，用户的 `doc/ADB_DEVICE_WORKFLOW.md` 保持未跟踪且未被改动 |

## 2. 唯一真实硬件范围

当前只能依赖：

- Redmi K70 Ultra（ADB 曾显示 `2407FRK8EC / rothko`）。
- Xiaomi Mi 10。
- 一台 Mac，负责源码、Gradle/JDK 17、Android SDK、ADB 和 logcat。

因此：

- 所有网络、Profile、Chat 和音视频验收必须让两台手机交换 host/client 或发起/接收角色。
- Mac 可以执行静态检查、单元测试、构建、安装和日志收集，但不能替代第二台真实手机的 OEM/BLE/Wi‑Fi/音频验证。
- 不把 iPhone、HarmonyOS、第三台 Android、平板、专用路由器或硬件实验室列为当前阻塞项。
- 具体执行矩阵见 [HARDWARE_TEST_MATRIX.md](HARDWARE_TEST_MATRIX.zh-CN.md)。

## 3. 当前构建与仓库基线

2026-07-16 在 `phase2/core-ui` / `0941a8b` 从 clean 输出重新运行：

```bash
./gradlew clean testDebugUnitTest assembleDebug lintDebug --continue
```

结果为 41 tests 全通过、assemble 成功、lint 0 errors / 0 warnings、Kotlin 源码编译无 warning；APK SHA-256 与完整记录见
[PHASE2_CORE_UI.md](PHASE2_CORE_UI.zh-CN.md)。下方 2026-07-15 数据保留为审计历史快照。

2026-07-15 在 Mac 重新运行：

```bash
./gradlew assembleDebug lintDebug testDebugUnitTest --continue
```

结果：

- `assembleDebug`：成功。
- `lintDebug`：成功，0 errors / 160 warnings。
- `testDebugUnitTest`：NO-SOURCE。
- Gradle 报告存在将来与 Gradle 9 不兼容的 deprecated features。
- `git diff --check`：无 whitespace error。

仓库状态（2026-07-16 复核，计数必须写明口径）：

- 分支：`master-3`。
- HEAD：`a0964cf`，commit 本身停留在 2026-07-07 左右的状态。
- 37 个 tracked modified + 2 个 tracked deleted，约 6089 additions / 1096 deletions。
- untracked：默认目录折叠口径（`git status --porcelain`）为 77 条；展开口径（`--untracked-files=all`）为 113 个文件。2026-07-15 文档整理前的 104 是历史快照，不再作为当前值引用。
- 绝大多数当前 Presence/ReUI/Profile media 新文件尚未形成可恢复 commit。
- 2026-07-16 新增 untracked 交付物：`local-connect-showcase.html` 与深/浅两张长图 PNG（对外展示页，见根 README）。
- 最大 Kotlin 类约为：ClientActivity 1241 行、ChatActivity 1066、ProfileActivity 1037、ChatSession 737、BleScanner 696、MainActivity 599。

结论：当前产品能力主要存在于脏工作树中。实施 P0 前必须先建立 checkpoint；`Local Connect back` 在迁移后的当前磁盘上已经不存在，应重新创建只读快照或用明确 git tag/branch 取代双份可编辑源码。

## 4. 当前正确架构

```text
两台手机持续 BLE presence 广播 + BLE 扫描
                    │
                    ├─ 雷达显示轻量 Profile preview
                    │
                    └─ 一方 Say hi / 对方明确接受
                               │
                               ▼
                    按需创建 Wi‑Fi Direct 群
                               │
                               ▼
                 TCP Chat / Profile / File / Diagnostics
```

这条路线解决的是：在没有 Wi‑Fi group 时，两台手机都可以同时作为 BLE advertiser 和 scanner；只有用户接受后才决定谁成为 Wi‑Fi group owner。

不得恢复的旧路线：两端提前创建 Wi‑Fi Direct group，再试图同时发现/加入。Wi‑Fi Direct GO/client 的互斥会重新制造“双主机、双等待、互相不可见”。

## 5. 项目完成度

### 5.1 已完成到“代码存在”的能力

- Foreground `PresenceService` 持续提供可被发现状态。
- BLE presence 广播与主页持续扫描解耦于 Wi‑Fi group。
- stable `peerId` 广播和 Radar 主路径去重。
- 同时互点时按 peerId 字典序仲裁角色。
- 请求携带 nonce；按需 host 用一次性、限时 nonce 发放加密 Wi‑Fi 凭据。
- BLE 凭据交换使用 ECDH + AES-GCM，并可派生六位 pairing code。
- Radar 最多显示 8 个头像，稳定分布，无头像有字符 fallback。
- 我的 Profile 支持 Vitals、最多 6 个媒体、最多 10 个 prompt、prompt 音频、媒体排序和视频画质选择。
- Profile 大照片/视频使用文件存储 + `FILE_CHUNK(purpose=profile)`，不再把照片/视频 base64 塞入 JSON/BLE。注意：avatar（~768px）与 prompt 音频仍以 base64 内联在 Profile JSON 中；Phase 1 已把承载该 JSON 的 SignalChannel 改为 4 MiB 有界 UTF-8 行读取并增加 Profile schema 校验。
- Chat 支持文字、语音、图片、视频、Profile 同步和进程存活期间的文件续传。
- 图片全屏查看已有采样解码、EXIF 旋转、fit-center、双击/捏合和平移。
- 语音消息已有播放/暂停/继续/进度/重播。
- TCP 实时 PCM 音频和 MJPEG 视频原型存在。
- 中英文资源、Onboarding、权限引导、Bluetooth off 状态和设置入口存在。
- Debug APK 能构建，Lint 已无 error。

这些条目仍需区分“源码存在”和“两机验收通过”。没有完整矩阵结果前，不应对外写“稳定完成”。

### 5.2 部分完成

| 能力 | 已有部分 | 仍缺部分 |
| --- | --- | --- |
| 同时发现与被发现 | BLE advertise + scan 架构正确 | MIUI scan start/stop 节流、20 秒 GATT 重建、能力/失败状态反馈 |
| 身份 | stable peerId | legacy nickname substring fallback、session/auth identity |
| Consent | 前台确认页、后台通知、nonce | 通知丢 BLE address、固定 notification id、多请求队列、进程死亡恢复 |
| 配对安全 | BLE ECDH/AES-GCM、client pairing code | host clean UI 不显示 code；无实际双端核对；TCP 未加密/认证 |
| Profile | 文件化媒体、样例 hero/chips/content、Owner preview、容器自适应网格 | K70/Mi10 渐进头像/媒体截图验收 |
| AI Profile Studio | app-owned gateway、cloud consent、双端 schema、严格 App/系统输出语言、日额度、逐字段可编辑应用且不自动保存；K70 一次真实请求与不自动保存通过 | Mi 10 真实请求、两机交叉语言/断网/保存/P2P 同步、生产 HTTPS gateway/认证/持久预算 |
| Radar | 多头像、去重、stale eviction、selected card、loading/retry、`+N` policy | `+N` 渲染 fixture、两机截图与 clone 回归 |
| Chat | 基本消息/媒体、紧凑 header/composer、连接恢复 banner | delivered/failed/retry、日期/unread、后台通知、持久会话、控制帧优先级 |
| Voice | 暂停/继续/进度/重播、真实 amplitude metadata/waveform | scrub、倍速、audio focus/route、录音取消锁定 |
| Diagnostics | 单一控制台、两传输 selector、link/capability/records、安全 export、Git/device | 两机吞吐记录和 export 内容验收 |
| Moderation | 关键词/NFKC、肤色启发式、视频三帧、音频格式检查 | 真实 NLP/NSFW/ASR；当前 UI 不能宣称 AI 或完整安全保护 |
| Calls | 双向原型与基础 stats | codec/jitter/FEC/heartbeat/congestion、mute/flip camera、超时、安全媒体会话 |
| Wi‑Fi restore | release binding/reconnect 尝试 | Android/OEM 无法保证无感恢复，需要准确 UI 和两机记录 |

### 5.3 尚未完成

- 统一 connection state machine：`Idle → Discovering → Requesting → AwaitingConsent → Hosting/Joining → Authenticating → Connected → Recovering/Failed`。
- 持久 `PendingConnectionRequest`、多请求 notification、requestId 和明确过期模型。
- BLE operation isolation：scan/profile/request/credential 各自 operation/generation/cancellation。
- 等 `onServiceAdded` 成功后再 advertise，并向 UI 暴露真实 advertiser health。
- 会话身份认证、TCP 全链路加密、replay protection 和所有 channel 的 session token。
- HELLO/Profile/Text/Call/Control/legacy media 已有独立上限；仍缺基于真实媒体样本的兼容阈值回归和跨实现测试向量。
- SignalChannel 已从无界 `readLine()` 迁移为有界 UTF-8 行读取；仍是 V4 文本行协议，尚未版本化为长度前缀帧。
- control/chat/file 优先级或分通道；当前单 sendExecutor 可让大 Profile 视频阻塞文字和挂断。
- 进程死亡后的文件续传、pending request 和 chat/session 恢复。
- 协议 fuzz tests、instrumentation tests、CI 实际运行记录。
- Phase 2 样例 UI 的 K70/Mi10 逐屏截图、真实麦克风波形和 Diagnostics 双机验收。
- 生产级实时音视频。
- 完整 accessibility、200% 字体、横屏/分屏、TalkBack、RTL 和资源清理。
- Release signing/R8、debug applicationId 区分、dependency locking、可复现发布与版本升级规则（`versionCode = 1` / `versionName = "0.1"` 已存在，缺的是发布流程而非版本字段）。

## 6. P0：扩大测试前必须处理

### P0.1 先固定可恢复基线

1. 创建当前工作树完整备份；若恢复 `Local Connect back`，它只作只读 snapshot，不作第二条开发主线。
2. 按 Presence、Pairing/Security、Profile/Media、UI、Docs/Tests 拆分 commit。
3. 每个 commit 跑 assemble/lint/tests；当前没有 tests 时至少记录 NO-SOURCE，不能写“测试通过”。

### P0.2 BLE 扫描与广告生命周期

真实 MIUI 日志曾出现：

- `App 'com.localconnect.speedtest' is scanning too frequently`
- 后续 `MIUI PERMISSION DENIED`

当前 direct connect 仍使用 4 秒 scan、stop、1 秒后重新 scan，最长 90 秒。Presence 又每 20 秒调用 advertiser.start，而 start 会先 stop advertising 并关闭 GATT server。

**20 秒 re-arm 的原因（2026-07-16 补记）：** `PresenceService` 代码注释说明它是刻意的 workaround——某些芯片在服务完一次 GATT read 后会静默停止广播，且不回调任何错误。因此修复不能只删除定时器：理想方向是"检测到停播才重建"，但 advertiser callback 未必报告静默停播，最终方案可能需要 health probe、分层退避与 Bluetooth 状态监听，并在两台现有小米/红米真机上验证。

实施方向：

- [~] app 级扫描协调：`e571d18` 已保证单扫描租约；单次连续扫描与缓存事件发布仍待完成。
- Direct flow 订阅 stable peerId 的最新地址，不自行循环 start/stop。
- [~] Presence 已取消 20 秒无条件重建，按启动失败/超时或完整 Profile 会话结束恢复一次；
  Profile 改变沿用 service start 刷新，Bluetooth 恢复监听与两机验证仍待完成。
- scan/profile/request/credential operation 各自持有 generation、timeout 和 callback，不共用一组 mutable mode flags。

### P0.3 Consent、Pairing 与 Channel 安全

当前 nonce 是请求中携带的 bearer secret，尚未与 peerId、双方 public keys、requestId 做完整 cryptographic binding。Pairing code 只在 client 仪式页展示，host clean mode 仅写隐藏 log，因此用户无法真正核对。

必须：

1. request 生成唯一 requestId，持久保存 address/peerId/nonce/time/status。
2. KDF transcript 至少绑定 protocol、双方 peerId、双方 public key、requestId 和 nonce。
3. 两端显示并明确核对同一 code；不做核对就删除“安全信道/确认码已验证”的文案。
4. 从 BLE shared secret 派生 session key，认证/加密 Chat、Signal、File、Audio、Video channel。
5. 所有 socket 首帧验证 session token/MAC；随机端口和 Wi‑Fi passphrase 不是身份认证。

**工作量口径（2026-07-16 补记）：** 复用现有 BLE ECDH/AES-GCM 比引入新密码学栈便宜，但不是现成小改动——派生的 AES key 目前只存在于 `BleScanner` 与 `BleHostAdvertiser` 内部，KDF 仅为 ECDH shared secret 的 SHA-256，尚未绑定双方身份/角色/requestId/nonce/协议版本/channel label。延伸到 TCP 仍需设计 HKDF/transcript、密钥生命周期与跨组件交接、首帧认证、replay protection 和双机兼容测试。

**新增 backlog：peerId 轮换（2026-07-16）。** 当前 4 字节 peerId 在安装/应用数据生命周期内保持稳定，与 display name 一起明文进入 BLE service data；Profile preview 还可经无应用层认证的 GATT 读取。这使附近观察者可以跨时间、跨地点关联同一设备的出现记录，抵消了系统级 BLE MAC 随机化的隐私设计。方案需把轮换标识（按时间纪元）、已配对方可解析和 Profile preview 访问控制作为一个整体设计，不能只替换广播 ID。

### P0.4 协议边界和内存

Phase 1 首批纯防御 diff 已移除通用 `MAX_PAYLOAD = 256 MB`，并消除聊天图片/音频 moderation 的 `file.readBytes()`。下列条目中前五项已在代码与 JVM tests 层完成，但仍待两机兼容回归：

必须：

- [x] 为 frame type 设置独立上限，收发两端在分配前校验。
- [x] SignalChannel 使用 bounded UTF-8 reader，超限、畸形 UTF-8、NUL 和未知 command 断开。
- [x] `FILE_CHUNK` 限制 8 KiB header + 64 KiB data，并校验 total/offset/metadata。
- [x] HELLO/Profile/File/Signal JSON 有 schema、深度、字段、数组和字符串长度限制。
- [x] moderation 使用 sampled/file-streaming 输入，不整文件复制到 heap。
- [x] JVM tests 覆盖负数、整数溢出边界、oversize header、未知 command、非法 offset/depth/字段；仍缺 socket fuzz、乱序分块集成测试和 instrumentation。

### P0.5 两机矩阵

修复不能只以 build pass 结束。至少完成 N1–N8、P1–P7、C1–C5，并交换 A/B 角色；失败保留 logcat 和 commit/worktree 标识。

## 7. 用户体验 backlog

### P1.1 Peer Profile

`0941a8b` 的代码层已完成下列样例结构；K70/Mi10 渐进刷新与逐屏截图仍待验收：

目标按用户样例实现：

- [x] 全宽 hero cover、底部渐变和 name/age overlay。
- [x] ABOUT ME。
- [x] occupation/education/location/interests chips。
- [x] prompt 强调卡。
- [x] 图片、视频、prompt 交替的长内容流。
- [x] edge-to-edge bottom action。
- [~] 加载、缩略图升级、视频未到达和失败占位已有；BLE/Chat 两机渐进刷新仍待验收。

Owner Profile 编辑页已保留 Vitals/双列媒体/Prompt，grid 按实际容器宽度重排，并增加
“Preview as others see me”。

### P1.2 Nearby Radar

保留多头像雷达，不恢复旧列表或单人卡片栈。补齐：

- [x] 样例底部 selected-person summary + Say hi。
- [x] 每个 peer 的 loading/error/retry。
- [x] 超过 8 人时保留最后一格为 `+N`，人数与可见头像口径一致。
- [x] 不展示伪精确距离；位置只是隐私友好的视觉排布。
- 同一 stable peerId 的地址变化不得形成 clone。

### P1.3 Chat、照片与 Voice

- [x] Header 将实时语音/视频收进右侧图标，不再额外占一整行。
- [x] Composer 合并为单行输入 + `+` attachment panel；发送键按输入状态出现。
- [~] 连接中断 banner 和既有 transfer progress 已有；sending/delivered/failed/retry、日期分隔仍缺。
- 照片 viewer 增加明确 close 控件、TalkBack/performClick，并在两机上验证竖/横/EXIF/长图。
- [x] 录音时生成最多 48 个归一化 amplitude peaks，经 feature 协商随 voice metadata 发送；已停止 path hash 伪波形。
- 增加 scrub、倍速、audio focus、耳机/蓝牙 route 和录音取消/锁定反馈。

### P1.4 Diagnostics

Host/Client picker 已合并成单一控制台；下列为代码完成、真机数据待验收：

- [x] Wi‑Fi Direct / Google Nearby segmented control。
- [x] Live link/signal、throughput records、capability、export。
- [x] app version、Git SHA、设备/ROM 信息。
- [x] 导出不包含 SSID、passphrase、key、完整 peerId、Profile 内容或自由备注。
- [x] 原始 IP/日志/调试工具只在 debug build 可见。

### P1.5 Privacy、Safety 与状态诚实

- 添加本地 block list、forget connection、清理收到媒体和撤销信任。
- 清楚区分：Profile 持久保存；chat 正文仅内存；session cache 在优雅退出清理；进程崩溃可能留 orphan。
- “messages checked on device”改成“experimental basic safety filters”；当前不是 AI、ASR 或可靠 NSFW 模型。
- Audio/Video call 在稳定前标记 Experimental，不声称 720p/1080p 能力只因测速达标。
- 权限被拒、Bluetooth off、advertiser unsupported、scan throttled、notification denied、foreground service killed 都给可操作状态。

## 8. 开发端 backlog

### P1

- 建立 connection/domain state machine，Activity 只渲染 state。
- 拆分大类：Discovery、Pairing、Session、ProfileRepository、MediaRepository、Diagnostics。
- 用 coroutine/Flow 或等价的结构化并发替代散落 Handler/thread 和 process-global router。
- 单元测试覆盖 peerId/same-name/crossed-tap/nonce/parser/file resume/Profile migration。
- instrumentation 覆盖权限、Activity recreation、Bluetooth toggle、EXIF viewer。
- 建立 CI：lint、unit、assemble、format/static analysis、secret scan。
- 处理 160 warnings，优先 accessibility、hardcoded string、ExifInterface、overdraw、unused resources。
- 启动时清扫 orphan session/profile-preview/media import 文件，设置容量/TTL。
- 当前协议文档补 UserProfile schema、BLE UUID/permission/KDF、test vectors 和 threat model。

### P2

- 包名由 `com.localconnect.speedtest` 迁移到正式 namespace，debug/release 使用不同 applicationId/name。注意口径：当前包名不产品化，但技术上不阻止上架；真正阻止发布的是缺 release signing、可复现发布流程与商店要求核验。
- release signing、R8、dependency locking、版本升级规则、Git SHA diagnostics（versionCode/versionName 字段已存在）。
- 亮色主题、RTL、横屏/分屏/折叠屏属于软件适配；在没有额外真机时可做 emulator/static 检查，但不声称真机验收。
- 真正的 ASR/NSFW/NLP 模型只在明确产品需求、模型体积与性能预算后实施。
- WebRTC/Opus/H.264 在基本两机连接和 session security 稳定后再进入主线。

## 9. 已舍弃与暂停

| 起始时间 | 方案 | 状态/原因 |
| --- | --- | --- |
| 2026-07-07 起 | V3 手工 host/client 作为普通用户入口 | 舍弃；仅保留诊断工具 |
| 2026-07-07 起 | 固定 Wi‑Fi group 凭据 | 舍弃；已改随机凭据 |
| 2026-07-07 至 07-11 逐步 | display name/MAC 作为主要身份 | 舍弃；主路径改 stable peerId，legacy fallback 仍待删除 |
| 2026-07-07 起 | UDP PCM/JPEG 实时音视频 | 舍弃；已被 TCP 原型替代，长期目标为标准媒体栈 |
| 2026-07-08 起 | Profile 照片/视频 base64-in-JSON | 舍弃；已改文件 + FILE_CHUNK |
| 2026-07-08 起 | PROFILE_CHUNK type 8 | 退役且字节值不得复用；统一 FILE_CHUNK(purpose=profile) |
| 2026-07-10 起 | Tinder 式一次一人的首页卡片栈 | 舍弃为主方向；采用用户样例的多头像 Radar |
| 2026-07-11 起 | 预建 Wi‑Fi group / `startDualPresence` 解决同时发现 | 明确拒绝；会重新引入 GO/client 互斥 |
| 2026-07-15 起 | `Local Connect back` 作为第二条可编辑主线 | 舍弃；只允许只读 snapshot/archive，且当前磁盘上目录已不存在 |
| 2026-07-15 起 | iOS/HarmonyOS/跨平台实施 | 暂停；没有对应真机，旧计划移入 `doc/old/` |
| 持续 | Compose 全量重写 | 不采用；当前 View/Material3 足以继续收敛 |
| 持续 | RSSI 映射精确物理距离 | 不采用；隐私和测量误差均不适合 |

## 10. 推荐实施顺序与完成定义

### Phase 0：保存现状

- 完整 snapshot。
- 整理 git 状态并拆 commit。
- 构建/lint 记录关联到 commit。

完成定义：任意当前 APK 都能由明确 commit/worktree 重建。

### Phase 1：连接与安全 P0

- ScanCoordinator 单租约与 advertiser Profile-session health 已完成代码/单测；缓存事件流、Bluetooth 恢复、完整 operation isolation 与 N1–N8 待完成。
- 持久 request/notification queue。
- transcript-bound pairing、session authentication/encryption。
- per-frame bounds 与 bounded SignalChannel 已完成首批代码/单测；下一步是 control priority 与两机兼容回归。

完成定义：两机交换角色跑完 N1–N8；重复 5 次无 clone、双等待、错误 peer 或不可取消 loading。

### Phase 2：核心样例 UI

- [x] Peer Profile（代码）。
- [x] Radar selected card（代码）。
- [x] Chat header/composer（代码）。
- [x] 真实 Voice waveform（代码/单测）。
- [x] Unified Diagnostics（代码/安全 export 单测）。
- [ ] K70/Mi10 交换角色逐屏截图和真机交互验收。

完成定义：在两台手机上按用户样例逐屏截图对照，主要层级、尺寸、状态和交互一致。

### Phase 3：媒体与恢复

- 控制/文件优先级。
- 持久 resume 与 cache policy。
- Voice audio focus/route。
- 图片/视频失败与重试。

完成定义：P1–P7、C1–C3 双向通过，进程被杀行为和数据留存文案一致。

### 2026-07-17 Phase 3/4 实施状态（含二次审查回写）

Phase 3 主体代码已落地（commit 7f31f1f 控制/媒体分离、1b442a6 TransferLedger/audio focus/重试），二次审查确认了四个缺陷并已全部修复：

1. 重连后 ledger 重放与 `sendProfile` 会把同一 Profile 媒体排队两次 → 新增 `queuedFileSends` 去重 + `remoteCompletedSends`（对端已 ACK 的文件不再重发，直接解决"二次进入 Profile 慢"）。
2. 发送成功此前在本地 socket 写完即上报 → 改为端到端：ACK=成功、NACK=校验失败、30 秒无确认=失败；NACK 经 HELLO `file_nack` feature 门控（旧版收到未知控制命令会断链）。legacy 整文件帧路径无 ACK 机制，保留本地写入语义并注释说明。
3. ledger 写入无 fsync、fallback 先删旧文件 → 改为 fsync 后 rename，旧数据在新字节落盘前绝不删除。
4. 矩阵 P7 行与代码冲突 → 已更新为新预期（跨进程续传 + 不重复渲染，待两机验证）。

仍未完成（如实保留）：ledger 不绑定 peer/session（等 Phase 1 会话认证）；ChatSession socket 层集成测试；两机 P1–P7、C1–C3 全量回归；voice route/noisy-device。

Phase 4 状态：R8/资源收缩已启用、可选本地签名、CI workflow（触发分支已修正为 master/fix/phase* + 手动触发）、versionCode 改为 first-parent 提交计数派生（版本策略成立）。仍缺：正式签名密钥与签名验证、CI 实际运行记录（仓库无 remote）、dependency locking、TalkBack/字体/横屏检查。

**Calls 决策记录（2026-07-17）**：当前阶段保留 Experimental TCP 实时音视频，不迁移 WebRTC/标准媒体栈；迁移评估推迟到 Phase 1 会话安全（密钥交接与首帧认证）落地之后，因为任何媒体栈在未认证的传输层上都不该对外宣称安全。

### Phase 4：Calls、无障碍与 Release

- 先决定保留 Experimental TCP calls 还是迁移标准媒体栈。
- TalkBack、字体、横屏/分屏软件检查。
- CI、release config、versioning、docs。

完成定义：C4–C5 达到明确指标；0 lint error、关键 warning 清零、非 NO-SOURCE tests、可重复签名构建。

## 11. 当前一句话结论

当前版应继续作为唯一主线：它已经拥有正确的 BLE presence + 按需 Wi‑Fi Direct 方向和较丰富的产品原型，但在完成两机连接稳定性、请求/会话安全、协议边界、自动测试以及样例级 UI 之前，仍不应对外称为稳定、安全或可发布的消费者应用。
