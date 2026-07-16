# 文档-代码匹配性复审与增长建议（Claude 审计）

> **文档状态：CURRENT / 第三方复审意见。**
> **出处：Claude（claude-fable-5）于 2026-07-15 对当前 `master-3` 工作树与 doc/ 当前文档逐条对照后的结论。**
> **补充复核：Codex（codex_gpt-5）于 2026-07-15 对本文结构、代码证据、修正项、Roadmap 与增长建议进行独立核验；见第 7 节。**
> **性质：** 本文是对 [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.md) 的复审与补充，不替代它作为首要事实依据；两者冲突时以逐行代码证据为准。
> **已完成：** 主审计文档全部关键论断的源码逐条核实、协议文档交叉校验、roadmap 排序复审、增长方向建议。**2026-07-16：第 3 节全部修正项与第 7 节 Codex 限定意见已回写至 [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.md) 与 [LOCAL_CONNECT_PROTOCOL_V4.md](LOCAL_CONNECT_PROTOCOL_V4.md)；peerId 轮换已进入主审计 P0.3 backlog。**
> **未完成：** 回写后的结论仍待两机矩阵验证；对外展示页（根目录 `local-connect-showcase.html` 及长图）中的"原型"项转正需以真机回归为准。
> **已舍弃或暂停：** 无新增舍弃项；本文不推翻主审计的任何舍弃决定。

## 1. 复审总结论

主审计文档与代码的匹配度非常高：绝大多数论断能在源码中逐条对上，包括六个最大类的行数逐行精确一致。错误极少，主要问题是几处"正确但不完整"的表述和一个协议文档内部自相矛盾。"build passed 不等于验收"的采用规则和对自身安全缺口的诚实披露是正确方法论，应保持。

## 2. 逐条核实为正确的关键论断

| 文档论断 | 代码证据 | 结果 |
| --- | --- | --- |
| 通用 256 MB 帧上限过大 | `ChatProtocol.kt:43` `MAX_PAYLOAD = 256 * 1024 * 1024` | 属实 |
| SignalChannel 无界 `readLine()` | `SignalChannel.kt:172` | 属实 |
| 20 秒强制重建广告/GATT | `PresenceService.kt` `RE_ARM_MS = 20_000`；`BlePresenceAdvertiser.start()` 先 `stop()` 再重开 GATT server | 属实（但见 3.3） |
| nonce 120 秒时效 | `BleHostAdvertiser.kt:408` `ALLOWANCE_TTL_MS = 120_000` | 属实 |
| ECDH + AES-GCM、v2 格式绑定请求 nonce | `BleConstants.kt:21-39` | 属实 |
| legacy 昵称 substring fallback 仍在 | `ClientActivity.kt:403`、`:552` 双向 `contains()` 匹配 | 属实 |
| Radar 上限 8 人 | `ui/RadarView.kt:177` `MAX_BUBBLES = 8` | 属实 |
| 诊断仍是 Host/Client 双控制台选择器 | `SettingsSheet.kt:80-89` `showDiagnosticsPicker()` | 属实 |
| moderation 整文件读入 heap | `ChatActivity.kt:876`、`:919` `file.readBytes()` | 属实 |
| TCP session 无认证 | ChatSession/transport 无任何 token/auth 逻辑 | 属实 |
| host clean UI 不显示 pairing code | HostActivity 无 pairingCode 引用 | 属实 |
| `testDebugUnitTest` NO-SOURCE | `app/src/test`、`app/src/androidTest` 目录不存在 | 属实 |
| 六个最大类行数（1241/1066/1037/737/696/599） | `wc -l` 逐行精确一致 | 属实 |
| 协议端口 45678/45680 | `net/Protocol.kt:18`、`chat/ChatProtocol.kt:17` | 属实 |

## 3. 发现的不足与错误（已于 2026-07-16 回写至对应文档）

### 3.1 协议文档内部自相矛盾（真正的错误）

[LOCAL_CONNECT_PROTOCOL_V4.md](LOCAL_CONNECT_PROTOCOL_V4.md) 的 HELLO 示例 JSON（features 数组）仍包含 `"profile_manifest"`，而同文下方明确说明 `profile_manifest` 已随 PROFILE_CHUNK 一起移除。示例必须更新，否则跨端实现者会照抄错误示例。

### 3.2 "不再把大媒体 base64 塞进 JSON"表述不完整

照片/视频确实已文件化，但 avatar（~768px）和 prompt 音频仍是 base64 内联在 Profile JSON 里（`ProfileActivity.kt:705` `audioB64`）。协议文档如实披露了这点，但主审计 5.1 的措辞容易被读成全部媒体已文件化。更重要的是两个事实的组合未被任何文档指出：几十到几百 KB 的 base64 profile shell 恰恰走的是无界 `readLine()` 的 SignalChannel——最大的实际 payload 走在最没有边界保护的通道上。

### 3.3 20 秒 re-arm 只被记为"风险"，没记原因

`PresenceService.kt` 的代码注释说明 re-arm 是刻意的：某些芯片在 GATT read 之后会静默停止广播。主审计只把"20 秒强制重启"列为风险；如果按 P0.2 修复时直接删掉 re-arm，会重新引入静默停播 bug。正确修复方向是"检测到停播才重建"，而非"永不重建"。此 rationale 应写入主审计 P0.2。

### 3.4 仓库计数已过时

2026-07-15 复核实际为 37 modified + 2 deleted + 77 untracked；主审计写"38 tracked modified"且只给整理前的 104 untracked。作为首要依据文档应记录整理后的当前值——这正是文档自己定义的诚实标准。

### 3.5 文档完全遗漏的安全课题：stable peerId 是永久追踪标识符

Android 系统做 BLE MAC 随机化就是为了防跟踪，而 app 在广播里明文放一个永不轮换的 peerId，等于绕过系统防护——任何人用通用 BLE 扫描工具即可长期跟踪一台手机的物理位置，并读到姓名/头像 preview。对主打"隐私友好、无服务器"的产品这是定位级矛盾。建议进入 backlog：peerId 按时间纪元轮换 + 已配对设备可解析（类似 BLE resolvable private address 思路），未配对陌生人只能看到短期 ID。

## 4. 对 Roadmap 的复审意见

Phase 0（快照）→ Phase 1（连接+安全）→ Phase 2（UI）→ Phase 3（媒体恢复）→ Phase 4（发布）的总顺序正确，"先固定可恢复基线"排在一切之前尤其正确——6000+ 行改动躺在脏工作树里是当前最大单点风险。补充：

### 4.1 安全性

1. **Phase 1 内部应再排序。** per-frame 上限、SignalChannel 行长度上限、JSON schema 限制是纯防御性小 diff，不需要两机回归即可验证，应最先做；统一状态机是大重构，需要完整 N1–N8。两者成本差一个数量级，不应并列。给 `readLine()` 加行长上限是一行改动，应立即做。
2. **最便宜的高价值项：** BLE ECDH 共享密钥已存在（BleCrypto 已能派生 AES-GCM key 和六位码），从它派生 session key 去 MAC/加密 TCP 首帧，大部分基础设施现成——不需要引入新密码学栈，复用现有 transcript 即可。这比 P0.3 字面看起来便宜。
3. **peerId 轮换**（见 3.5）应作为新增 backlog 项。
4. **配对码双端显示既是安全项也是 UX 项：** 应做成两端同时弹出的仪式化界面（类似系统蓝牙配对），这是普通用户唯一能理解的"安全感"来源，比任何加密文案有效。

### 4.2 用户体验

1. **0 人状态比 8 人布局更重要。** 空雷达是新用户遇到的第一个也是最常见的界面；如果只是安静地转，用户 30 秒内就会卸载。P1.2 应加：空状态明确解释（"附近还没有人使用"）+ 直接邀请动作（见 5.2.1）。
2. **电量是信任问题。** 持续扫描 + 20 秒重建 GATT 会出现在系统电量排行榜上，MIUI 还会因此杀后台。P0.2 的 ScanCoordinator 应把"后台 duty-cycle 降频"列为验收标准，而不只是消除 throttle 报错。
3. **P1.5 的状态诚实原则完全正确**（不宣称 AI moderation、标 Experimental）：原型期产品被用户抓到一次虚假宣称，口碑损失远大于功能缺失。

## 5. 增加用户数量与活跃度

结构性判断：**本地直连产品的核心增长指标不是安装量，是密度。** 无服务器近场应用，用户 A 装了但方圆 50 米没有第二个用户，产品价值为零。宣发和代码都必须围绕"让两个人同时同地拥有这个 app"设计。

### 5.1 宣发侧（不需要写代码）

1. **按场景集中投放，不做广域宣传。** 大学社团、hackathon、展会、桌游店、相亲/交友活动、音乐节——一次只打透一个物理场所。100 个分散用户价值为零，30 个同校用户就能形成体验闭环。可与活动主办方合作，把"现场用 Local Connect 互加"做成活动环节。
2. **用"离线/无服务器"做差异化叙事。** 无账号、无云端、断网可用，天然区别于所有交友 app。地铁、飞机、演唱会（基站过载）、网络故障是现成故事场景。前提是先完成 P0.3，否则宣传隐私反而引来打脸（主审计自身也是此要求）。
3. **拍"两台手机、零网络"演示短视频。** 飞行模式下互发照片/视频、雷达上看到对方；视觉冲击强、适合短视频平台，成本只是两台现有测试机。
4. **先用工具属性获客，交友属性留存。** 把"安卓跨品牌离线互传"（相当于跨厂商 AirDrop）作为宣传入口，获客阻力远小于直接宣传近场交友。

### 5.2 代码侧（可实现的增长机制）

1. **离线邀请 = 内置病毒环。** 收方必须安装才能通信，而文件传输能力已存在。做"邀请附近的朋友"按钮：通过系统分享/Quick Share 把 APK 本体或安装链接发给对方，全程无需网络。每次真实使用场景天然是一次装机转化。应直接做进雷达空状态（P1.2）。
2. **活动/房间模式。** 临时可见分组（输入同一活动码后互相可见），配合 5.1.1 的场景化落地——主办方发一个码，全场互相可见。比等待陌生人自然相遇的密度门槛低得多。
3. **"再次相遇"通知做留存。** 本地保存见过的 peer（peerId + 首字符头像，纯本地、可清除），曾聊过的人再次出现在附近时给 opt-in 通知。近场社交的天然复访钩子，且不需要服务器。
4. **度量问题要提前决策。** 无服务器意味着对"多少人用、在哪失败"完全失明，宣发无法归因。至少做本地统计页（发现次数、连接成功率，用户可查看和选择性分享）+ 商店后台数据。是否加 opt-in 匿名遥测是产品价值观决策，应明确写入文档而不是回避。
5. **增长的真正前置项是把 P2 发布工程提前。** `com.localconnect.speedtest` 包名、debug 签名、无 versioning 意味着当前无法上架或让普通用户安装。只要有任何宣发计划，包名迁移 + release signing 必须提到宣发之前。最根本一条：**N1–N8 两机矩阵稳定通过之前不做任何拉新**——近场产品的首次体验失败是当着朋友面发生的，负面口碑传播和产品本身一样是 P2P 的。

## 6. 一句话结论

文档质量与诚实度远超典型 side project，与代码匹配度接近满分；需要修的是协议文档 HELLO 示例、re-arm rationale 缺失和仓库计数过时；roadmap 方向正确但应把小 diff 防御项从大重构中拆出先做，并补上 peerId 轮换这个被遗漏的隐私课题；增长上密度优先于规模，离线 APK 邀请 + 活动房间模式是最匹配产品本质的两个代码侧增长机制，而发布工程和两机稳定性是任何宣发动作的硬前置。

## 7. Codex 二次复核（codex_gpt-5）

> **出处：Codex（codex_gpt-5），2026-07-15。**
> **复核方式：** 只读检查本文、文档索引、主审计、协议文档、Gradle 配置与所引用源码；未修改业务代码。
> **总判定：** 本文的代码审计部分高可信，但不应把 Roadmap 与增长建议视为已经完成的工程验证。14 条代码事实均实质成立；五个待修正问题中四个成立，仓库计数项需要明确统计口径；另有若干建议存在技术性过度简化。

### 7.1 已确认准确

1. 本文确实包含六个原始一级部分，文件名与原始抬头均标明 Claude、`claude-fable-5` 和 2026-07-15。
2. [README.md](README.md) 已登记本文，并保留 [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.md) 的首要依据地位。
3. 第 2 节的 14 条代码论断均实质成立，包括 256 MB 通用上限、SignalChannel 无界 `readLine()`、20 秒 re-arm、120 秒 nonce、Radar 8 人、TCP session 无认证和测试源码缺失。
4. HELLO 示例确实仍包含已移除的 `profile_manifest`，与当前实现和同文说明冲突。
5. avatar 与 prompt 音频仍以 base64 存在完整 Profile JSON 中，而该 JSON 确实经过无界 SignalChannel。
6. stable peerId 的跟踪风险成立：当前实现生成持久化 32-bit install ID，并将它与 display name 放入明文 BLE service data；Profile preview 还可经无需应用层认证的 GATT 读取。
7. 复核时 `git diff --check` 通过。Claude 文档创建后没有业务源码文件发生修改，但整个仓库仍包含此前遗留的大量未提交业务代码，不能据此称工作树干净。

### 7.2 需要修正或加限定的地方

#### 7.2.1 仓库计数必须说明口径

复核时仓库状态为 37 个 tracked modified、2 个 tracked deleted。默认 `git status --porcelain` 把未跟踪目录折叠后显示 77 个未跟踪条目；使用 `--untracked-files=all` 则是 113 个未跟踪文件。因此第 3.4 节的“77 untracked”只在目录折叠口径下成立。

主审计写的是“文档整理前有 104 个 untracked 文件”，属于带时间说明的历史快照，不应简单归类为计算错误；如果要展示当前值，应同时写明命令、时间和是否展开目录。

#### 7.2.2 bounded SignalChannel 不是一行改动

标准 `BufferedReader.readLine()` 没有最大长度参数。“给 `readLine()` 加行长上限是一行改动”不成立。应实现 bounded reader 或版本化长度前缀帧，在超限时断开，并同步调整发送端、异常处理和 parser tests。它仍是应优先处理的小型防御任务，但不是单行修复。

#### 7.2.3 ECDH 复用成本被低估

BLE ECDH/AES-GCM 能力确实存在，但派生的 AES key 当前只保存在 `BleScanner` 与 `BleHostAdvertiser` 内部，没有交给 Chat、Signal、File、Audio 或 Video channel。当前 KDF 只是 ECDH shared secret 经 SHA-256，尚未绑定双方身份、角色、requestId、nonce、协议版本或 channel label。

因此“复用现有密码学能力比重新引入一套密码学栈便宜”成立，但仍需设计 HKDF/transcript、密钥生命周期、跨组件安全传递、首帧认证、replay protection 和双机兼容测试，不能描述为接近现成的小改动。第 2 节对应证据也应引用 `BleCrypto.kt`、`BleHostAdvertiser.kt` 和 `BleScanner.kt` 的实际实现，而不只引用 UUID/格式常量。

#### 7.2.4 发布工程的理由写错了一部分

`com.localconnect.speedtest` 作为 applicationId 不够产品化，但技术上不会自动阻止上架。项目也不是“无 versioning”：`app/build.gradle.kts` 已有 `versionCode = 1` 和 `versionName = "0.1"`。

当前真正缺少的是正式 release signing 配置、可重复发布流程、版本升级规则、发布构建验证以及商店要求核验。应把“当前无法上架”的原因改成这些实际缺口。

#### 7.2.5 peerId 风险成立，但措辞应精确

peerId 在当前安装/应用数据生命周期内保持稳定；清除应用数据或重装后会改变，所以不应写成绝对“永不轮换”。它允许附近观察者跨时间、跨地点关联同一设备的出现记录，但不等于直接获得 GPS 坐标。

display name 可从 BLE scan response 读取；头像/Profile preview 需要连接公开 GATT characteristic 并按当前分片协议读取，并非所有通用扫描器会自动显示，但附近攻击者无需应用层认证即可实现。轮换标识、已配对方解析和 Profile preview 访问控制应共同设计，不能只替换广播 ID。

#### 7.2.6 离线 APK 邀请需要安全与分发限制

通过 Quick Share 发送 APK 在技术上可行，但接收方需要允许未知来源安装，并引入来源信任、签名一致性、升级、恶意 APK 冒充和商店分发问题；安装链接本身通常仍需要网络。该方案更适合作为受控活动或开发测试能力，不宜直接定为正式增长主路径。

#### 7.2.7 re-arm 的替代方案还需真机验证

保留 20 秒 re-arm 的历史 rationale 是正确的，但“检测到停播才重建”未必能直接依赖 Android advertiser callback，因为现有问题正是芯片静默停播。最终方案可能需要 health probe、分层退避、Bluetooth 状态监听与两台现有小米/红米真机验证；不能只删除定时器，也不能把“检测”当作已存在能力。

### 7.3 Codex 结论

Claude 复审对当前代码风险的识别总体准确，适合作为 [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.md) 的辅助意见；“接近满分”属于主观质量评价，不是可复现指标。采纳 Roadmap 前应先修正计数口径、bounded reader 工作量、ECDH key handoff/KDF、发布配置和 APK 分发安全这几处表述，并继续以逐行代码证据和两台 Android 真机矩阵作为最终判断依据。
