[English](START_FROM_SCRATCH.md) | **简体中文**

# Local Connect：从零开始

> **文档状态：CURRENT / 新机器、新终端、新 AI session 的首个操作入口。**
> **最后更新：2026-07-19（America/Chicago）。**
> **已完成：** 当前 Mac 构建链、两台 Android 真机 ADB 工作流、BLE 双向发现、Debug loopback AI gateway、AI Profile Studio 真实 provider 单机链路、严格语言字段与自动测试。
> **未完成：** AI Profile Studio 的中英文双机真机回归、生产 HTTPS gateway、完整 N1–N8/P1–P7/C1–C5 发布门禁、用户可验证认证与完整加密。
> **已舍弃或暂停：** V3 手动 Host/Client 主流程、把 provider key 放进 APK、Android 直连 OpenAI、局域网公开无认证代理、iOS/HarmonyOS/额外硬件适配。
> **事实优先级：** 代码与 [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.zh-CN.md) 优先于规划；详细入口见 [APPENDIX_INDEX.md](APPENDIX_INDEX.zh-CN.md)。

这份文档解决一个问题：不依赖旧聊天记录，从一台干净 Mac 和当前仓库开始，如何理解、构建、运行并验收 Local Connect。

## 1. 先记住项目边界

当前真实硬件只有：

- Redmi K70 Ultra，常用 ADB serial：`BU9HLF59DETKY94H`。
- Xiaomi Mi 10，常用 ADB serial：`e3613b9f`。
- 一台 Mac，负责源码、Gradle、Android SDK/ADB 和开发 AI gateway。

安装前始终以 `adb devices -l` 的实时结果为准，不要假设 serial 永远不变。

项目有两条相互独立的链路：

```text
P2P 主链路（离线优先）
Android A ← BLE 发现 → Android B
Android A ← Wi-Fi Direct/LAN + TCP → Android B
Profile、聊天、图片、视频、语音走设备直连

可选 AI 链路（需要网络与明确同意）
Android → Local Connect gateway → OpenAI
只发送当次 notes、tone、当前 App 语言、每日随机限流 ID
```

AI 不可用时，附近发现、连接、聊天和手写 Profile 必须继续工作。

## 2. 打开正确仓库

当前 Mac 的主工作副本：

```text
/Users/richardy/Documents/Doc/Side Project/Local Connect
```

进入目录：

```zsh
cd "/Users/richardy/Documents/Doc/Side Project/Local Connect"
git status --short
```

工作树可能包含用户尚未提交的业务改动。不要执行 `git reset --hard`、`git checkout -- .`，也不要覆盖与当前任务无关的修改。

## 3. Mac 环境

当前已知可用配置：

```zsh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
```

检查：

```zsh
java -version
adb version
python3 --version
```

项目使用：

- JDK 17 / Android Studio JBR。
- Android SDK platform-tools、platform 34、build-tools 34。
- Python 3 标准库；开发 gateway 不要求额外 pip package。
- `local.properties` 的 `sdk.dir` 必须指向当前 Mac SDK。

## 4. 第一次建立可信构建基线

先运行不依赖真机或 provider key 的检查：

```zsh
python3 tools/ai-proxy/test_server.py

JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
  ./gradlew testDebugUnitTest assembleDebug
```

2026-07-19 当前结果：

- Python gateway：6 tests 通过。
- Android JVM：67 tests 通过。
- `assembleDebug`：通过。

APK 位于：

```text
app/build/outputs/apk/debug/app-debug.apk
```

构建通过只证明编译、资源和自动测试通过，不等于两机功能验收完成。

## 5. 安全启动开发 AI gateway

开发 gateway 默认只监听 Mac loopback `127.0.0.1:8787`。Provider key 只能存在于网关进程环境，不能进入 APK、Gradle property、Git、截图或文档。

本指南不读取、复制或描述用户私有的 `doc/openai_key_shell.sh`。使用它与否由用户自己决定。

无私有脚本时，可在单独终端隐藏输入新 key：

```zsh
export OPENAI_API_KEY="$(python3 -c 'import getpass; print(getpass.getpass("OpenAI API key (hidden): "))')"
export OPENAI_PROFILE_MODEL=gpt-5.6-luna
export PORT=8787
python3 tools/ai-proxy/server.py
```

每次修改 `tools/ai-proxy/server.py` 后必须 `Ctrl+C` 并重启 gateway；旧 Python 进程不会自动加载新代码。

健康检查：

```zsh
curl http://127.0.0.1:8787/health
```

期望包含：

```json
{"ok":true,"providerConfigured":true}
```

## 6. 构建带开发 endpoint 的 APK

手机里的 `127.0.0.1` 是手机自己。开发模式用 `adb reverse` 把手机端口映射到 Mac gateway：

```zsh
./gradlew assembleDebug \
  -PLOCAL_CONNECT_AI_BASE_URL=http://127.0.0.1:8787
```

如果改变 endpoint，必须重新构建 APK。

正式用户不需要 ADB 或 Mac。生产版应使用自有 HTTPS gateway：

```text
https://<your-production-domain>
```

Release 代码拒绝明文 HTTP；生产 gateway 还必须补身份/设备证明、持久化额度、全局预算、监控和合规政策。

## 7. 连接、安装两台手机

```zsh
ADB="$HOME/Library/Android/sdk/platform-tools/adb"
APK="app/build/outputs/apk/debug/app-debug.apk"

"$ADB" devices -l
"$ADB" -s BU9HLF59DETKY94H reverse tcp:8787 tcp:8787
"$ADB" -s e3613b9f reverse tcp:8787 tcp:8787
```

K70 通常可直接覆盖安装：

```zsh
"$ADB" -s BU9HLF59DETKY94H install -r "$APK"
```

Mi 10 若报 `INSTALL_FAILED_USER_RESTRICTED`，不要反复强装；推到 Download 后手动安装：

```zsh
"$ADB" -s e3613b9f push "$APK" /sdcard/Download/LocalConnect-debug.apk
```

然后在 Mi 10 文件管理器 → Download 中覆盖安装。`-r` 或签名一致的手动覆盖会保留应用数据；签名不一致时只能卸载重装，而卸载会清空本机数据。

拔线、重启手机或重启 ADB 后，应重新执行 `adb reverse`。

## 8. AI Profile Studio 的语言契约

修复后的请求是严格四字段 JSON：

```json
{
  "task": "profile_draft",
  "notes": "user-entered notes",
  "tone": "warm | witty | direct",
  "output_language": "en | zh-Hans"
}
```

语言来源是当前生效的 App resources locale：

- App 设为“跟随系统”时，中文系统 → `zh-Hans`，英文系统 → `en`。
- App 手动设为中文或 English 时，显式 App 语言优先。
- 项目目前只提供简体中文和英文 UI；其他系统语言暂回退到英文 AI 输出。
- `output_language` 优先于 notes；英文 UI 输入中文 notes 仍应输出英文，反之亦然。

Gateway 会拒绝未知/缺失语言字段，并要求模型所有面向用户的生成字段遵循指定语言。Prompt key 本身仍使用协议固定英文 key，不做翻译。

## 9. AI 真机最小验收

两台手机分别执行，且不要使用真实敏感资料：

1. 设置 App 为“跟随系统”，系统切换到 English。
2. 输入中文测试 notes，生成结果必须是英文。
3. 将系统/App 切到中文，重启页面。
4. 输入英文测试 notes，生成结果必须是简体中文。
5. 首次 consent 点取消，确认没有请求且不扣额度。
6. 同意后生成；取消一个字段，应用后该字段原值不变。
7. 应用建议但不点 Profile Save，强制重启后建议不得持久化。
8. 移除 `adb reverse` 或关闭 gateway，确认错误可操作且手写编辑仍可用。

本地 ledger 按“尝试次数”计数，在网络派发前原子扣除；provider 失败不退款。当前 UI 若写“drafts left/还可生成”，应理解为尝试额度，后续文案应统一改为 attempts。

## 10. P2P 最小验收

1. 两台手机打开“可被发现”，同时停留在 Discover/Nearby。
2. 双方都必须看到对方，且没有重复头像。
3. A 点 B，B 接受，进入聊天并交换文字和一项媒体。
4. 断开后交换角色，由 B 发起。
5. 两机在约 1 秒内同时互点，确认仲裁后只有一个连接流程。
6. 退出聊天，确认 Wi-Fi/扫描状态可恢复。

完整编号、通过标准和留证要求见 [HARDWARE_TEST_MATRIX.md](HARDWARE_TEST_MATRIX.zh-CN.md)。

## 11. 常见失败定位

| 现象 | 先检查 |
| --- | --- |
| `provider_key=missing` | Key 是否导出到启动 Python 的同一个终端；不要打印 key |
| Gateway 400 `invalid_request` | Android APK 与 gateway 是否来自同一版 schema；修改 server 后是否重启 |
| 手机 AI 网络错误 | `curl /health`、`adb reverse --list`、APK endpoint 是否重新构建 |
| `INSTALL_FAILED_USER_RESTRICTED` | Mi 10 手动安装或开启 MIUI“通过 USB 安装” |
| ADB 不能自动点击 Mi 10 | MIUI 未开启“USB 调试（安全设置）”；可以手动操作，不应降低 Activity export 安全性 |
| 两机突然不在 `adb devices` | 解锁、重新插线、确认数据线/USB 模式，再重做 reverse |
| 字体底部被裁 | 查找固定 dp 高度与全局 padding 的冲突；按钮应 `wrap_content` + 合理 `minHeight` |
| AI 输出语言错误 | 确认 request 含 `output_language`，gateway 已重启，测试 notes 使用相反语言验证 |

## 12. 完成一次工作后的收尾

```zsh
git diff --check
git status --short
```

然后：

1. 把自动测试和真机结果分别写清，不能用构建通过替代真机通过。
2. 工程事实回写 `CURRENT_STATE_AND_AUDIT.md` 或 `HARDWARE_TEST_MATRIX.md`。
3. 新操作步骤回写对应手册。
4. 新文档登记到 `doc/README.md`。
5. 旧路线移到 `doc/old/`，不要与当前入口并列。

## 13. 新 AI coding session 的建议开场

可直接提供以下任务上下文：

```text
先完整阅读：
1. doc/START_FROM_SCRATCH.md
2. doc/CURRENT_STATE_AND_AUDIT.md
3. doc/APPENDIX_INDEX.md
4. 与当前任务直接相关的协议或手册

保留脏工作树，不读取 doc/openai_key_shell.sh，不把构建通过写成真机完成。
当前硬件只有 K70 Ultra、Mi 10 和一台 Mac。
```
