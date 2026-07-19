[English](PHASE2_CORE_UI.md) | **简体中文**

# Phase 2：核心样例级 UI

2026-07-16 在 `phase2/core-ui` 实施。

## 可恢复提交

| Commit | 范围 |
| --- | --- |
| `880847c` | Peer Profile、Radar 选中卡/`+N`、紧凑 Chat UI |
| `1323ff9` | 真实语音波形、统一 Diagnostics、Owner preview/媒体网格 |
| `0941a8b` | CameraX API 更新，清除剩余 Kotlin 源码弃用 warning |

## 已包含

- Profile hero、About、资料 chips、prompt 卡片、照片/视频渐进内容与底部操作。
- “以他人视角预览”以及按实际宽度计算的双列媒体网格。
- 多头像雷达、选中对端摘要卡、加载/失败/重试、`Say hi` 与真实 `+N`。
- 紧凑聊天 header、连接/恢复 banner、单行 composer、附件面板和 mic/send 切换。
- 每 200 ms 采集真实录音振幅，协商 `voice_waveform_v1` 后发送最多 48 bars。
- 单一 Diagnostics 页面，展示链路、能力、版本/Git SHA、设备/ROM、受限历史与脱敏导出。

## 边界

代码和 JVM gate 已通过，但 K70/Mi 10 逐屏截图、真实振幅、渐进头像、传输诊断与大字体仍需真机验收。送达/失败/重试回执、日期/未读分隔、波形拖动/倍速/路由、完整进程死亡恢复和 Phase 1 会话加密不属于本切片。

记录基线：41 JVM tests，lint 0/0，Kotlin 源码无 warning，APK SHA-256 `7e44b87a93ba073d4775baa684e2e1139fe08d92f49ee0575900e9bea3448f76`。
