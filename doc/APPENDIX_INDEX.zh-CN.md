[English](APPENDIX_INDEX.md) | **简体中文**

# Local Connect 附录索引

> **文档状态：CURRENT / `START_FROM_SCRATCH.md` 的导航附录。**
> **最后更新：2026-07-19。**
> **已完成：** 当前事实、操作手册、规格、代码入口、测试产物和历史归档均建立索引。
> **未完成：** 完整 threat model、生产发布手册、完整 BLE GATT/UserProfile schema 仍需独立成文。
> **已舍弃或暂停：** `old/` 中的旧 V3/V4 逐轮计划不再作为当前实现入口。

本文件不重复解释项目；从零操作请先读 [START_FROM_SCRATCH.md](START_FROM_SCRATCH.zh-CN.md)。

## A. 当前事实与优先级

| 优先级 | 文档 | 用途 |
| --- | --- | --- |
| 1 | [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.zh-CN.md) | 当前完成度、风险、证据和下一步；文档事实首要依据 |
| 2 | [LOCAL_CONNECT_PROTOCOL_V4.md](LOCAL_CONNECT_PROTOCOL_V4.zh-CN.md) | 当前聊天/Profile/文件协议与安全缺口 |
| 3 | [HARDWARE_TEST_MATRIX.md](HARDWARE_TEST_MATRIX.zh-CN.md) | K70 + Mi 10 + Mac 的唯一真机验收标准 |
| 4 | 代码与自动测试 | 文档冲突时以可复现代码证据为准 |

## B. 操作手册

| 文档 | 从哪里用 |
| --- | --- |
| [START_FROM_SCRATCH.md](START_FROM_SCRATCH.zh-CN.md) | 新机器、新终端、新 coding session 的总入口 |
| [ADB_DEVICE_WORKFLOW.md](ADB_DEVICE_WORKFLOW.zh-CN.md) | 构建、指定 serial 安装、push/pull 文件 |
| [AI_GATEWAY_SETUP.md](AI_GATEWAY_SETUP.zh-CN.md) | 开发 AI gateway、endpoint、reverse、隐私边界和 AI 验收 |
| [CONNECT_LATENCY_DIAGNOSIS.md](CONNECT_LATENCY_DIAGNOSIS.zh-CN.md) | 分析 BLE/GATT/Wi-Fi/TCP 连接慢点 |

## C. 规格与规划（不是已实现事实）

| 文档 | 状态口径 |
| --- | --- |
| [AI_FEATURES_SPEC.md](AI_FEATURES_SPEC.zh-CN.md) | Profile Studio 已进入 MVP；Icebreakers、Diary、Report Judge 等仍是规划 |
| [BUSINESS_COMPLIANCE_AND_MONETIZATION.md](BUSINESS_COMPLIANCE_AND_MONETIZATION.zh-CN.md) | 商业、成本与地区合规研究；法律结论需专业复核 |

## D. 关键代码入口

### D1. 附近发现与连接

| 路径 | 责任 |
| --- | --- |
| `app/src/main/java/com/localconnect/speedtest/MainActivity.kt` | 雷达、同时广播/扫描、选人、打招呼入口 |
| `app/src/main/java/com/localconnect/speedtest/PresenceService.kt` | 后台可被发现生命周期 |
| `app/src/main/java/com/localconnect/speedtest/ble/` | BLE 广播、扫描、GATT Profile preview、身份合并 |
| `app/src/main/java/com/localconnect/speedtest/host/` | 按需 Host 流程 |
| `app/src/main/java/com/localconnect/speedtest/client/` | Client 加入与连接能力流程 |

### D2. Profile 与 UI

| 路径 | 责任 |
| --- | --- |
| `ProfileActivity.kt` | 本机 Profile 编辑、保存、AI Profile Studio 入口 |
| `PeerDetailActivity.kt` | 附近对端基础资料详情 |
| `model/UserProfile.kt` | Profile 模型与序列化 |
| `res/layout/activity_main.xml` | Radar 和选中 peer 卡片；Say hi 字体修复位于此处 |
| `res/layout/activity_profile.xml` | My Profile 双列媒体与编辑布局 |

### D3. AI

| 路径 | 责任 |
| --- | --- |
| `ai/AiGateway.kt` | Task/Result/能力抽象；含 `AiOutputLanguage` |
| `ai/RemoteAiGateway.kt` | Android → app-owned gateway；严格发送四字段请求 |
| `ai/ProfileDraftJsonValidator.kt` | Android 端严格 response schema 与长度限制 |
| `ai/AiUsageLedger.kt` | 本机每日尝试额度、原子持久化 |
| `ai/AiConsentStore.kt` | 云端 AI 同意状态 |
| `tools/ai-proxy/server.py` | Mac loopback gateway、provider prompt/schema、服务端限流 |
| `tools/ai-proxy/test_server.py` | Gateway request/response validator tests |

### D4. Chat 与媒体

| 路径 | 责任 |
| --- | --- |
| `chat/ChatProtocol.kt` | V4 帧定义 |
| `chat/ChatSession.kt` | 会话读写、Profile/消息/文件处理 |
| `chat/ChatActivity.kt` | Chat UI、媒体、语音播放与录制 |
| `chat/TransferLedger.kt` | 文件跨进程接收续传账本 |
| `chat/VoiceWaveform.kt` | 真实语音波形数据处理 |

## E. AI Profile request contract

| 字段 | 允许值/边界 | 来源 |
| --- | --- | --- |
| `task` | 固定 `profile_draft` | Android 代码 |
| `notes` | 非空、trim 后 ≤1000 chars | 用户当次输入 |
| `tone` | `warm` / `witty` / `direct` | 用户选择 |
| `output_language` | `en` / `zh-Hans` | 当前生效 App/系统语言 |
| Header `X-Local-Connect-Client-Day` | 每日轮换 UUID | Android 本机随机生成 |

Gateway response 只能包含：

- `draft`: `bio`, `interests`, `work`, `school`, `hometown`, `prompts`。
- `processing`: `location`, `provider`, `model`。

未知字段、超长字段、未知/重复 prompt key、空建议均被拒绝，拒绝后不得修改 Profile。

## F. 当前硬件与常用命令

```text
K70 Ultra  serial: BU9HLF59DETKY94H
Mi 10      serial: e3613b9f
Android SDK: ~/Library/Android/sdk
```

```zsh
ADB="$HOME/Library/Android/sdk/platform-tools/adb"
APK="app/build/outputs/apk/debug/app-debug.apk"

"$ADB" devices -l
"$ADB" -s BU9HLF59DETKY94H reverse tcp:8787 tcp:8787
"$ADB" -s e3613b9f reverse tcp:8787 tcp:8787
"$ADB" -s BU9HLF59DETKY94H install -r "$APK"
"$ADB" -s e3613b9f push "$APK" /sdcard/Download/LocalConnect-debug.apk
```

## G. 构建和证据产物

| 产物 | 路径 |
| --- | --- |
| Debug APK | `app/build/outputs/apk/debug/app-debug.apk` |
| Android test XML | `app/build/test-results/testDebugUnitTest/` |
| Android test HTML | `app/build/reports/tests/testDebugUnitTest/` |
| Lint report | `app/build/reports/lint-results-debug.html` |
| Gradle problems report | `build/reports/problems/problems-report.html` |
| 对外单页 | `local-connect-showcase.html` |

真机证据应记录 APK/工作树、设备系统/ROM、场景编号、角色方向、结果、截图/录屏和脱敏日志。不得记录 provider key、Wi-Fi 凭据、完整 peerId、私密 Profile 或聊天正文。

## H. 当前已知限制

- 开发 AI gateway 是 loopback 工具，不是生产服务。
- 修改 gateway Python 后必须重启进程。
- Mi 10 可能拒绝 `adb install` 和 ADB 点击；手动安装/操作是允许的验收方式。
- Debug `adb reverse` 依赖当前 USB/无线 ADB 会话，断开后要重建。
- AI 每日本机额度按尝试计数；网络/provider 失败不退款。
- AI output language 现仅覆盖英文与简体中文。
- P2P 仍缺完整用户可验证认证和经审计的端到端加密。
- 生产签名、HTTPS gateway、服务端身份/额度/监控/合规尚未完成。

## I. 阶段记录与历史归档

当前阶段记录：

- [PHASE0_BASELINE.md](PHASE0_BASELINE.zh-CN.md)
- [PHASE1_PROTOCOL_DEFENSE.md](PHASE1_PROTOCOL_DEFENSE.zh-CN.md)
- [PHASE1_BLE_PROFILE_PROGRESSIVE.md](PHASE1_BLE_PROFILE_PROGRESSIVE.zh-CN.md)
- [PHASE1_BLE_LIFECYCLE_LINT.md](PHASE1_BLE_LIFECYCLE_LINT.zh-CN.md)
- [PHASE2_CORE_UI.md](PHASE2_CORE_UI.zh-CN.md)

过时文档统一从 [old/README.md](old/README.zh-CN.md) 查找。历史文档只用于追溯，不应复制旧命令或旧架构覆盖当前实现。
