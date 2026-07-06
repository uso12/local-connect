# LocalConnect 测速（双机热点直连实验工具）

两台安卓手机之间的**热点直连**吞吐 / 延迟 / 信号强度实测工具，为后续的近场互联 App 做链路能力摸底。
所有数据只在两台设备间传输，不经过互联网，完全可在断网（飞行模式 + 热点）环境下使用。

## 架构

- **发现（UDP 45678）**：客户端向广播地址 + 网关发送 `LC_DISCOVER`，主机回复设备信息
  （思路取自 [LocalSend 协议](https://github.com/localsend/protocol) 的 UDP 组播发现）。
- **测速（TCP 45679）**：极简版 iperf3 协议——`P` 延迟回显、`D` 主机全速下发、`U` 客户端全速上传，
  每 200ms 一个吞吐采样，实时画折线图。
- **信号**：客户端每秒读取 `WifiManager` 的 RSSI / 档位 / 协商速率 / 频段。
- **能力评估**：由平均速率 + 低谷速率(p10) + RTT 映射到"能支撑什么功能"（阈值可在
  `CapabilityAssessor.kt` 中调整）。
- **预留 AI 接口**：`moderation/ContentModerator.kt`，未来接入端侧内容审查模型时替换 `NoopModerator`。

## 构建

方式一（命令行，本机已验证）：

```powershell
.\gradlew.bat assembleDebug
```

APK 输出在 `app/build/outputs/apk/debug/app-debug.apk`。

方式二：用 Android Studio 打开本目录，直接 Run。

## 安装到两台手机

USB 连接手机（开启开发者选项 → USB 调试）：

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" devices
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s <设备序列号> install -r app\build\outputs\apk\debug\app-debug.apk
```

或者把 APK 传到手机上直接安装。

## 实验流程

1. **手机 A（主机）**：系统设置开启个人热点 → 打开 App → 「作为主机」→ 点「刷新 IP」，记下主机地址（通常 `192.168.x.1`）。
2. **手机 B（客户端）**：连接 A 的热点 → 打开 App → 「作为客户端」→ 授予定位权限（读 RSSI 必需）→ 点「自动发现」。
3. 在备注栏写上当前条件（如 `1米无遮挡`、`5米+一堵墙`），点「完整」跑 延迟+下载+上传。
4. 改变距离/遮挡，重复第 3 步。建议矩阵：
   - 距离：0.5m / 3m / 8m / 15m / 30m
   - 遮挡：无 / 一堵墙 / 两堵墙 / 人体遮挡（手机装口袋）
   - 频段：如果主机热点支持，分别测 2.4GHz 和 5GHz（5GHz 快但穿墙差）
5. 点「导出 CSV」把记录分享出来（微信/邮件/网盘），汇总分析 RSSI ↔ 吞吐的对应关系。

## RSSI → 预期能力参考（理论值，等实测校准）

| RSSI | 信号 | 典型热点吞吐 | 可支撑功能 |
|---|---|---|---|
| ≥ -55 dBm | 极好 | 100–400+ Mbps (5G) / 30–80 (2.4G) | 全部：1080p 视频、大文件秒传 |
| -55 ~ -67 | 良好 | 30–150 Mbps | 1080p 视频通话、快速文件传输 |
| -67 ~ -75 | 一般 | 5–40 Mbps | 720p 视频、图片秒发、语音无压力 |
| -75 ~ -82 | 较差 | 1–10 Mbps | 语音通话、图片慢传、文字流畅 |
| < -82 dBm | 很差 | <2 Mbps，易断流 | 只保文字/低码率语音，需重连策略 |

注意：RSSI 相同的情况下，2.4GHz 与 5GHz、不同手机芯片的实际吞吐差异很大——这正是要实测的原因。
实时功能（音视频通话）看**低谷速率 p10** 和 RTT，文件传输看**平均速率**。

## 开源参考

- [iperf3 安卓预编译](https://github.com/davidBar-On/android-iperf3)、[CellularLab (iPerf3 安卓客户端)](https://github.com/Abhi5h3k/CellularLab) — 吞吐测试协议参考
- [LocalSend 协议文档](https://github.com/localsend/protocol) — 局域网 UDP 发现 + REST 传输
- [WiFiAnalyzer (VREM)](https://github.com/VREMSoftwareDevelopment/WiFiAnalyzer) — RSSI/信道读取参考
- 后续近场发现：Google [Nearby Connections API](https://developers.google.com/nearby/connections/overview)（BLE + Wi-Fi Direct 自动切换）
