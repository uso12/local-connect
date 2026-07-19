[English](PHASE1_BLE_LIFECYCLE_LINT.md) | **简体中文**

# Phase 1：BLE 生命周期与 Lint

代码提交：`e571d18`，2026-07-16。

## 已包含

- `ScanCoordinator` 在进程内只允许一个低延迟 BLE scan lease；新页面接管前同步停止旧扫描。
- 不再每 20 秒无条件重建 advertiser。仅在启动失败/超时，或完整 Profile GATT 会话结束后恢复。
- GATT server 按连接数、完成 generation、disconnect + quiet period 触发一次性恢复，并兼容 OEM 缺失 disconnect 回调。
- 旧 `AdvertiseCallback` 不能覆盖新的广播尝试。
- 隐私安全日志记录 lease、连接数、serve 完成和恢复原因。
- 清除 161 个既有 Android lint warning；依赖/compile SDK 升级留给 Phase 4。
- 7 个 JVM tests 覆盖扫描租约和 advertiser 恢复时序。

## 自动验证记录

- clean build 成功，55 个 Gradle task 执行。
- 30 个 JVM tests 通过。
- lint 0 error / 0 warning。
- APK SHA-256：`dc16a2b38ca3e81e65b9a839cdaec78b93d3c2ca2f49e0edf4503f860b42a8ed`。

这仍不是完整 P0.2：进程级缓存结果流、Bluetooth 状态驱动恢复和完整 N1–N8 五轮双机证据仍待完成。
