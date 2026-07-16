# Local Connect

> **文档状态：当前入口（更新于 2026-07-16）**
>
> **已完成：** 代码已具备 Android 本地直连、BLE 附近发现、按需建立 Wi-Fi 链路、文字/媒体传输和 V4 协议骨架。
>
> **未完成：** 双机完整回归、可靠的同时广播与扫描、用户可验证配对、完整认证与加密、设计稿全部对齐、自动化测试覆盖。
>
> **已舍弃或暂停：** V3 手动 Host/Client 主流程、固定凭据、姓名作为设备身份、BLE 承载大文件、单人卡片式发现页；iOS/HarmonyOS/额外设备适配因当前硬件范围暂停。
> 当前结论与优先级以 [项目现状与综合审计](doc/CURRENT_STATE_AND_AUDIT.md) 为准；旧计划集中在 [doc/old](doc/old/README.md)。

Local Connect 是一个 Android 端离线近场通信原型。它不依赖云端账号或业务服务器，通过 BLE 发现附近设备，再按需建立 Wi-Fi Direct/局域网链路传输资料、消息和媒体。

## 当前硬件范围

当前可用于开发和验收的设备只有：

- Redmi K70 Ultra（ADB 型号 `2407FRK8EC` / `rothko`）
- Xiaomi Mi 10
- 一台 Mac（构建、ADB、日志采集）

因此当前完成标准是“两台 Android 手机在交换主客角色后都能通过”；iPhone、HarmonyOS、平板、多节点实验室、云端和专用路由器不作为当前阻塞项。完整步骤见 [双安卓 + Mac 测试矩阵](doc/HARDWARE_TEST_MATRIX.md)。

## 当前架构

```text
Android A                          Android B
   │                                  │
   ├──── BLE 广播 + 扫描（附近发现） ────┤
   │                                  │
   ├──── 用户发起连接 / 接受连接 ────────┤
   │                                  │
   └──── Wi-Fi Direct / LAN + TCP ─────┘
              资料、消息、媒体
```

- BLE 是当前附近发现与雷达页的数据来源；目标是每台手机同时可被发现并发现对方。
- Wi-Fi 链路只在需要资料或聊天传输时建立，避免“启动时两端同时抢建组”的竞态。
- TCP 承载 V4 帧、Profile、消息和文件分块；协议说明见 [V4 协议](doc/LOCAL_CONNECT_PROTOCOL_V4.md)。
- UDP 发现仍保留在诊断/兼容路径中，不是当前产品发现页的主架构。

### 隐私与安全边界

当前数据以本地设备直连为目标，不经过 Local Connect 云端服务器。但“本地直连”不等于已经完成安全通信：现有 pairing code、nonce gate 和协议校验仍属于原型能力，尚未形成双方用户可验证的配对、完整对端认证或经过审计的端到端加密。不要在完成这些工作前宣称“他人绝对无法读取”。

## 在当前 Mac 上构建

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export ANDROID_HOME="$HOME/Library/Android/sdk"
./gradlew assembleDebug lintDebug testDebugUnitTest --continue
```

APK 输出：

```text
app/build/outputs/apk/debug/app-debug.apk
```

安装到指定手机：

```bash
adb devices -l
adb -s <device_serial> install -r app/build/outputs/apk/debug/app-debug.apk
```

如果在 Windows PowerShell 中打开的是另一个工作副本，命令中的 APK 相对路径不变；关键是先让 VS Code/终端的根目录指向该副本。当前审计只以本目录 `Local Connect` 为准，不再同时编辑 `Local Connect back`。

## 两机验收顺序

1. 两台手机都安装同一 APK，授予蓝牙、附近设备、位置/通知等系统实际要求的权限。
2. 两台手机同时停留在 Nearby，确认 A 能看到 B 且 B 能看到 A。
3. A 发起连接，B 接受；验证双方资料、文字、图片、视频和语音消息。
4. 断开并交换角色，由 B 发起连接，重复主流程。
5. 在拒绝权限、关闭蓝牙、锁屏/回前台、进程重启和文件传输中断后重测。
6. 每项结果和日志按 [硬件测试矩阵](doc/HARDWARE_TEST_MATRIX.md) 记录，不用肉眼印象代替证据。

## 诊断与距离提示

RSSI 只能用于“更近/更远”的粗粒度提示。室内墙体、人体遮挡、手机天线与发射功率都会造成明显波动；不要把它展示为精确米数。诊断页可保留原始 RSSI、连接状态、吞吐、RTT 与导出记录，用户界面则应使用模糊距离等级。

## 文档入口

- [独立项目展示页](local-connect-showcase.html)：Claude 生成的单文件展示页，可离线直接打开，支持自适应主题、移动端阅读和打印导出 PDF；另有深/浅两张长图 PNG（`local-connect-showcase-dark/light.png`）用于聊天工具直接发送。
- [项目现状与综合审计](doc/CURRENT_STATE_AND_AUDIT.md)：合并 11:52 初审与完整 session/code 审计后的当前结论；2026-07-16 已回写复审修正项。
- [文档-代码复审与增长建议](doc/CLAUDE_AUDIT_REVIEW_AND_GROWTH.md)：Claude 逐条复审 + Codex 二次核验，含安全/增长补充意见。
- [双安卓 + Mac 测试矩阵](doc/HARDWARE_TEST_MATRIX.md)：唯一现实硬件下的验收步骤。
- [V4 协议](doc/LOCAL_CONNECT_PROTOCOL_V4.md)：当前协议格式、已有能力与安全缺口。
- [文档索引](doc/README.md)：当前文档和维护规则。
- [历史归档](doc/old/README.md)：过时、被替代或暂停的计划及原因。

## 历史演进

- V3：手动 Host/Client、固定凭据与早期 TCP/UDP 实验，已归档为 [VERSION_3_PLAN](doc/old/VERSION_3_PLAN.md)。
- V4：转向结构化帧、BLE 发现、按需 Wi-Fi 链路、Profile/文件分块和新 UI；当前状态以综合审计和 V4 协议为准。

参考阅读（非当前实现承诺）：

- [Android Wi-Fi Direct](https://developer.android.com/develop/connectivity/wifi/wifip2p)
- [Bluetooth Low Energy overview](https://developer.android.com/develop/connectivity/bluetooth/ble/ble-overview)
- [Google Nearby Connections](https://developers.google.com/nearby/connections/overview)
