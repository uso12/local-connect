[English](PHASE1_BLE_PROFILE_PROGRESSIVE.md) | **简体中文**

# Phase 1：BLE Profile 渐进加载

2026-07-16 在 `fix/progressive-ble-profile` 实施。

K70 → Mi 10 的复现表明：Mi 10 虽未在雷达缓存 K70，但收到请求后可以连接 GATT；问题是同意页 4 秒 fallback 早于 12 秒 BLE reader watchdog，于是只显示文字。后续聊天收到约 73 KB 图片和 4.7 MB 视频，说明大媒体 Wi-Fi 传输本身可用。

## 修改

- 同意页立即显示小型文字 payload，并保持不确定进度状态。
- BLE reader 在页面显示期间继续；完整 preview 到达后原地刷新头像/卡片。
- 失败或超时才停止 loading 并保留文字 fallback。
- BLE preview 不再内联 prompt 音频；最多带一个 160 px JPEG 缩略图。
- 视频在 BLE 阶段只发送封面，不发送可播放视频字节；完整媒体在连接后走 Wi-Fi。
- `LocalConnect.BLE` 只记录状态、字节/块计数、耗时和错误码，不记录姓名、peerId、地址、Profile、凭据或媒体。
- 5 个 JVM tests 覆盖 fallback、完成、重新观察、进程恢复和音频省略。

双机验证时应确认文字立即出现、头像随后原地亮起、完整照片/视频在进入聊天后到达，并交换角色重复。
