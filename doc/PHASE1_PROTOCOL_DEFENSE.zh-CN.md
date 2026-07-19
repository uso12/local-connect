[English](PHASE1_PROTOCOL_DEFENSE.md) | **简体中文**

# Phase 1：协议防御切片

2026-07-16 在 `phase1/protocol-defense` 实施。该切片只做无需改变双机会话设计即可验证的纯防御工作。

## 已包含

- 收发两端在分配 payload 前检查按帧类型独立上限。
- 有界 UTF-8 SignalChannel reader，拒绝畸形 UTF-8、NUL、超长和未知命令。
- HELLO、Profile、FILE_CONTROL、FILE_CHUNK 的字段、类型、范围、深度限制。
- 文件块 total/offset/checksum/purpose/kind 与跨块 metadata 一致性检查。
- BLE Profile preview 采用同一 Profile 预算并在回调前验证。
- moderation 改为文件采样/头读取，不再对收到的文件调用 `readBytes()`。
- 18 个 JVM tests 覆盖帧边界、行读取、schema、文件头和当前 Profile shell。

本切片没有实现会话认证/加密、request 持久化、peerId 轮换、完整 ScanCoordinator 或优先级调度。

```zsh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testDebugUnitTest assembleDebug lintDebug --continue
```

双机仍需交换角色验证发现、邀请、Profile、文字/语音/图片/视频、断线续传，并确认正常流量不出现预期之外的 invalid/rejected 日志。
