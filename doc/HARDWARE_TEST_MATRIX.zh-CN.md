[English](HARDWARE_TEST_MATRIX.md) | **简体中文**

# Local Connect 真实硬件测试矩阵

> **文档状态：CURRENT / 当前唯一硬件验收范围。**
> **最后更新：2026-07-19。**
> **已完成：** 已把测试计划收敛到现有两台安卓手机和一台 Mac；历史 session 已在这两类小米/红米设备上暴露过 BLE、权限、音频和媒体兼容问题。2026-07-18 用户确认已完成本轮最小双机回归 N1–N3、N7–N8。
> **未完成：** N4–N6、完整 N1–N8 留证及“交换角色重复 5 次”发布门禁尚未归档；本次用户确认没有附逐轮 logcat/截图，因此不把最小回归写成完整验收。
> **已舍弃或暂停：** iPhone、iPad、HarmonyOS、额外安卓机、专用路由器和硬件实验室测试；除非以后真实获得相应设备，否则不得把它们写成当前阻塞项。

## 可用设备

| 代号 | 设备 | 已知信息 | 主要用途 |
| --- | --- | --- | --- |
| A | Redmi K70 Ultra | ADB 曾识别为 `model:2407FRK8EC` / `device:rothko` | 新系统/OEM 行为、主客双角色、视频与性能 |
| B | Xiaomi Mi 10 | 历史 session 中作为另一台双机实测设备 | 较旧系统/OEM 行为、权限、BLE、音频、矢量资源兼容 |
| M | Mac | 当前源码、JDK 17、Android SDK、Gradle、ADB/logcat 所在机器 | 构建、安装、日志、静态检查、结果归档 |

如果设备系统版本或 ROM 改变，应在本表补充具体版本；不要仅凭设备名称推断 Android 版本。

## Mac 构建与安装

在项目根目录执行：

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
./gradlew assembleDebug lintDebug testDebugUnitTest --continue
```

当前已知基线（2026-07-15）：

- `assembleDebug`：通过。
- `lintDebug`：通过，0 error / 160 warnings。
- `testDebugUnitTest`：`NO-SOURCE`，不等于测试通过，而是没有测试源。

2026-07-19 当前 AI/ACK 工作树增量：`testDebugUnitTest` 67 tests 通过；AI gateway 6 个 Python tests 通过；带 loopback endpoint 的 `assembleDebug` 通过。2026-07-18 的 R8 `assembleRelease` 与 `lintDebug` 0/0 基线仍保留，但语言 contract 改动后尚未重跑 release/lint。Release 仍 unsigned，不等于可发布签名包。

查看设备并安装：

```bash
ADB="$HOME/Library/Android/sdk/platform-tools/adb"
"$ADB" devices -l
"$ADB" -s <设备序列号> install -r app/build/outputs/apk/debug/app-debug.apk
```

K70 Ultra 曾使用序列号 `BU9HLF59DETKY94H`；序列号可能随 ADB 环境变化，安装前仍以 `adb devices -l` 为准。

## 每次 P0 网络改动后的最小验收

每一项必须跑两遍：第一遍 A 为发起方/B 为接收方；第二遍交换角色。

| 编号 | 场景 | 操作 | 通过标准 |
| --- | --- | --- | --- |
| N1 | 同时发现与被发现 | 两机打开可被发现并停留雷达 2 分钟 | 双方持续看到对方且无重复头像；日志无扫描过频/权限拒绝 |
| N2 | 单向请求 | A 点 B，B 查看资料后接受 | 只为该请求建群；双方进入同一聊天；无手动 IP/端口操作 |
| N3 | 同时互点 | 两机在 1 秒内互点 | peerId 仲裁后只有一方建群，无双等待/双主机死锁 |
| N4 | 后台接受 | B 回桌面或锁屏，A 发请求，B 点通知接受 | 通知不覆盖错误的人；同意页可识别请求者；流程可继续 |
| N5 | 蓝牙恢复 | 扫描中关闭再打开蓝牙 | UI 显示准确原因并自动恢复；没有重复 peer 条目 |
| N6 | 地址变化 | 开关 B 的可被发现或蓝牙后重新出现 | A 按 stable peerId 合并同一人，不用 substring 昵称匹配 |
| N7 | 拒绝/超时/消失 | B 拒绝、离开范围或关闭蓝牙 | A 在有限时间内返回雷达，错误信息可操作，无无限 loading |
| N8 | Wi‑Fi 恢复 | 完成/中止聊天后退出 | 两机释放 P2P；原 Wi‑Fi 尽可能恢复；不能自动恢复时给清晰提示 |

## Profile 与媒体验收

| 编号 | 场景 | 通过标准 |
| --- | --- |
| P1 | 首次 Profile 预览 | 先出现有界缩略图；Wi‑Fi 后逐项升级；不等待大视频才显示照片 |
| P2 | 同名/近似名 | 使用相同名字以及 `Ann`/`Anna` 风格测试资料，始终按 peerId 连接正确设备 |
| P3 | 图片方向与缩放 | 分别发送竖图、横图、带 EXIF 旋转图；全屏初始 fit-center，双击/捏合/平移正确 |
| P4 | 大图片 | 导入手机相机原图，不 OOM，不在 UI 线程无采样解码全图 |
| P5 | Profile 视频 | 三档压缩分别测试；本机可播；对端完成传输后可播；失败有明确降级提示 |
| P6 | 断线续传 | 传输中暂时关闭 Wi‑Fi/离开页面再恢复 | 同一进程内按 offset 续传；不得重复渲染已完成文件 |
| P7 | 进程被杀 | 传输中强制停止 App 后重开 | 2026-07-17 起代码支持跨进程续传（TransferLedger，24h TTL）：重开后接收方按已存 offset 续传；已完成文件不得重复渲染；chat 方向的发送记录不自动重放（无会话身份绑定）。此行为仍待两机验证 |

## Chat、语音和实时通话验收

| 编号 | 场景 | 通过标准 |
| --- | --- |
| C1 | 文字与控制帧优先级 | 同时发送大 Profile 视频和文字/挂断信令 | 当前预期可能被单发送队列阻塞；修复后文字/挂断必须优先 |
| C2 | 语音消息 | 双方各录制安静、正常、长短语音 | 录制、发送、暂停、继续、重播正确；真实波形完成前标记为视觉占位 |
| C3 | 图片/视频消息 | 双方互发并中断一次 | 有进度、失败和重试；媒体不崩溃；会话退出后的清理符合提示 |
| C4 | 实时语音 | A/B 分别发起，检查双向声音、回声、路由 | 两边都能听到；结束后麦克风释放；不无限重连 |
| C5 | 实时视频 | A/B 分别发起并维持 3 分钟 | 双向画面、退出释放相机；记录卡顿/延迟；当前只作为实验功能验收 |

## AI Profile Studio 验收

| 编号 | 场景 | 通过标准 |
| --- | --- | --- |
| A1 | 首次同意/取消 | 取消 consent 不发送请求；同意后只发送当次 notes + tone + 当前 App 语言；设置中可关闭同意 |
| A2 | 建议编辑/保存 | 每个字段可单独取消、修改、应用；应用不自动保存；点原 Save 后才持久化 |
| A3 | 断网/网关停止 | 明确提示需要网络或网关；手动 Profile 编辑、保存和 P2P 连接不受影响 |
| A4 | schema/额度 | 未知字段/超长结果不修改 Profile；第 10 次后显示当日额度用完；Mac 网关限流独立生效 |
| A5 | 输出语言 | 英文 UI + 中文 notes 仍输出英文；中文 UI + 英文 notes 仍输出简体中文；两台 ROM 各跑一次 |

运行 Mac loopback 网关、给两台设备做 `adb reverse`、构建 endpoint 以及保留证据的命令见 [AI_GATEWAY_SETUP.md](AI_GATEWAY_SETUP.zh-CN.md)。当前 K70 已局部通过 A1（取消不扣额度）、A2（取消工作字段不覆盖；应用但不保存后重启恢复）和一次真实 provider 生成；K70 网关断开路径确认手写编辑继续可用，但按设计消耗一次尝试。Mi 10 仅完成页面布局检查，A5 与完整 A1–A4 双机归档仍未完成。

## Mac 上应保留的证据

每轮测试至少保存：

- APK 对应 commit 或工作树说明。
- 两台机的 Android/ROM 版本。
- 场景编号、角色方向、通过/失败和复现步骤。
- 失败前后各 30–60 秒的过滤 logcat。
- 视觉问题截图或录屏。

推荐日志命令：

```bash
ADB="$HOME/Library/Android/sdk/platform-tools/adb"
"$ADB" -s <设备序列号> logcat -v threadtime | tee localconnect-<device>-<scenario>.log
```

日志进入文档前必须删除 SSID、passphrase、密钥、完整 peerId、Profile 内容和其他个人信息。

## 不纳入当前验收的项目

- iOS/HarmonyOS 客户端与跨平台连接。
- 平板、折叠屏、电视和 Chromebook 真机。
- 第三台手机 mesh/中继或多人连接。
- 蜂窝网络、云服务器、账号系统和远程推送。
- 专业射频、丢包模拟器或独立网络实验室。

这些可以保留为未来研究方向，但不能阻塞当前两机 Android 原型的收敛。
