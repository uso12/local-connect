[English](AI_GATEWAY_SETUP.md) | **简体中文**

# Local Connect 安全 AI 网关与 Profile Studio 操作手册

> **文档状态：CURRENT / 当前 AI MVP 的唯一运行入口。**
> **最后更新：2026-07-19（America/Chicago）。**
> **已完成：** Android `AiGateway` 抽象、仅允许 HTTPS/Debug loopback 的 endpoint policy、双端 JSON schema 校验、当前 App/系统语言的严格 `output_language` contract、手机端原子日额度、首次云端同意、设置撤销入口、逐字段编辑/接受且不自动保存的 Profile Studio、Mac loopback Python 网关；Android 67 个 JVM tests 与网关 6 个 Python tests 已通过，Debug 构建成功；K70 已完成一次真实 provider 请求、逐字段拒绝和不自动保存验证。
> **未完成：** 新语言 contract 仍需在 K70 + Mi 10 各做“中文 UI + 英文 notes / 英文 UI + 中文 notes”的真实 provider 交叉验证；Mi 10 完整 AI 流程、当日 10 次额度边界、生产网关的 HTTPS 部署、身份/设备证明、持久化服务端配额、监控、隐私政策与地区合规尚未完成。
> **已舍弃：** 把 OpenAI key 写入 APK、Android 直接请求 OpenAI、在局域网开放无认证 HTTP 代理、AI 自动覆盖或自动保存 Profile。

## 1. 安全边界

```text
ProfileActivity
  └─ 只发送用户当次输入的 notes + tone + 当前 App 语言
       └─ Android AiGateway
            └─ Debug: adb reverse → Mac 127.0.0.1:8787
                 └─ Mac gateway（OPENAI_API_KEY 只在这里）
                      └─ OpenAI Responses API（严格 JSON schema，store=false）
```

- APK 只包含 `LOCAL_CONNECT_AI_BASE_URL`，不包含 provider key。
- Release 只接受 HTTPS；Debug 的 HTTP 只接受 `127.0.0.1`、`localhost` 或 `::1`，Android debug network policy 也只放行 loopback。
- 请求 body 只包含用户在 AI sheet 里主动输入的文字、tone 与当前 App 语言（`en` / `zh-Hans`）；另带一个每日轮换的随机 client ID header 用于限流。完整 Profile、照片、录音、聊天和 stable P2P peerId 不进入该请求。
- 手机与网关都拒绝未知字段、超长字段、未知/重复 prompt key、空建议和超大 response。
- 手机端 10 次/日是 UX 提醒；Mac 网关按每日随机 client ID 做 10 次/日、另有全局 30 次/日的进程内限制。daily ID 每天轮换，仍应在隐私文案中披露；该开发限制不是生产级计费防线。
- 网关日志只记录 request id、任务、状态码和延迟，不记录 notes、prompt 或模型输出。

## 2. 现有硬件范围

只使用当前已有设备：

- Redmi K70 Ultra：历史 ADB serial `BU9HLF59DETKY94H`。
- Xiaomi Mi 10：历史 ADB serial `e3613b9f`。
- Mac：运行源码、Android Studio JBR、Android SDK/ADB 和 Python 3 网关。

每次仍先以 `adb devices -l` 的当前 serial 为准。

## 3. 在 Mac 启动开发网关

项目不要求额外 Python package；macOS 当前 `/usr/bin/python3` 即可运行。

在一个单独终端进入项目根目录，隐藏输入 API key 后启动：

```zsh
export OPENAI_API_KEY="$(python3 -c 'import getpass; print(getpass.getpass("OpenAI API key (hidden): "))')"
python3 tools/ai-proxy/server.py
```

可选覆盖模型或端口：

```zsh
export OPENAI_PROFILE_MODEL=gpt-5.6-luna
export PORT=8787
python3 tools/ai-proxy/server.py
```

健康检查：

```zsh
curl http://127.0.0.1:8787/health
```

正常且已配置 key 时应看到 `providerConfigured:true`。不要把 key 写进 `gradle.properties`、`local.properties`、APK、截图或 git；`.env*` 已默认忽略，只有示例文件可跟踪。

修改 `tools/ai-proxy/server.py` 后必须停止并重启这个进程；Android 与旧 gateway schema 不一致时会收到 400。

## 4. 为两台手机构建、反向端口并安装

AI URL 是 build-time 配置，因此修改 URL 后必须重新构建 APK：

```zsh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"

./gradlew assembleDebug \
  -PLOCAL_CONNECT_AI_BASE_URL=http://127.0.0.1:8787
```

查看当前设备，然后分别建立 USB reverse：

```zsh
ADB="$ANDROID_HOME/platform-tools/adb"
"$ADB" devices -l

"$ADB" -s BU9HLF59DETKY94H reverse tcp:8787 tcp:8787
"$ADB" -s e3613b9f reverse tcp:8787 tcp:8787

"$ADB" -s BU9HLF59DETKY94H install -r app/build/outputs/apk/debug/app-debug.apk
"$ADB" -s e3613b9f install -r app/build/outputs/apk/debug/app-debug.apk
```

serial 变化时替换上面的值。拔掉 USB、重启设备或重启 ADB 后，`adb reverse` 可能需要重做。

## 5. Profile Studio 验收

1. 打开「我的 Profile」，确认 AI 卡片显示云端处理和剩余额度。
2. 第一次点击「用 AI 起草」，核对 consent 文案；取消后不得发出请求。
3. 同意后只输入愿意发送的 notes，分别试 warm / witty / direct。
4. 英文 UI 输入中文 notes，结果必须是英文；中文 UI 输入英文 notes，结果必须是简体中文。
5. 结果页逐项取消勾选、修改文字，再应用；未选字段必须保持原值。
6. 应用后退出且不点保存，重进时这些建议不应成为已保存 Profile。
7. 再应用并点保存，手写 Profile 持久化和 P2P 同步路径应与以前一致。
8. 关闭 Mac 网关或断网，UI 应显示可操作错误；手动 Profile 编辑始终可用。
9. 到「设置 → AI 处理与隐私」关闭云端同意；下次使用应再次显示 consent。

建议两台手机各跑一次，但 AI 本身不经过 P2P；双机目的在于验证两种 Android/ROM 的布局、网络错误和保存后 Profile 同步。

## 6. 自动检查

```zsh
python3 tools/ai-proxy/test_server.py

JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
  ./gradlew testDebugUnitTest assembleDebug lintDebug assembleRelease --continue
```

当前 release 产物仍是 unsigned；`assembleRelease` 通过只证明编译/R8/资源收缩通过，不代表发布签名已经完成。2026-07-19 语言 contract 改动后已复跑 `testDebugUnitTest assembleDebug`，未在本轮重跑 release/R8/lint。

## 7. 上生产前不能跳过的工作

Mac gateway 是 loopback-only 开发工具，不是线上服务。生产版本至少需要：

- 自有域名 HTTPS 网关，release APK 不接受 HTTP。
- 不能依赖可伪造的 daily UUID：使用平台 attestation、短期匿名令牌或账号授权，同时避免建立不必要的长期身份追踪。
- 服务端持久化的 per-user/per-install/global 预算与告警；客户端 ledger 不能作为成本安全边界。
- 请求超时、并发、重试、审计事件和故障隔离；仍不得记录用户内容。
- 明确的数据处理/保留/删除政策、OpenAI 数据控制配置及目标地区合规复核。

OpenAI key 安全、模型选择与 Structured Outputs 的实现依据分别见官方文档：[API key safety](https://help.openai.com/en/articles/5112595-best-practices-for-api-key-safety)、[model guidance](https://developers.openai.com/api/docs/guides/model-guidance?model=gpt-5.6)、[Structured Outputs](https://developers.openai.com/api/docs/guides/structured-outputs)。
