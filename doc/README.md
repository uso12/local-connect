# Local Connect 文档索引

> **文档状态：CURRENT / 当前入口。**
> **建立时间：2026-07-15；最后更新：2026-07-16（登记 Phase 2 核心样例 UI 代码切片）。**
> **已完成：** 根目录历史文档已分类；当前审计、协议、可恢复基线、Phase 1/2 执行记录和真实硬件测试矩阵已有唯一入口。
> **未完成：** 威胁模型、完整 BLE GATT/UserProfile schema、发布手册仍需在实现相应功能时补齐。
> **已舍弃或暂停：** iOS/HarmonyOS 实施、旧 V3/V4 逐轮计划、旧单人卡片栈 UI 方向不再放在当前文档区。

## 当前文档

| 文档 | 用途 | 是否作为当前事实 |
| --- | --- | --- |
| [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.md) | 项目完成度、风险和实施顺序；2026-07-15 合并审计 + 2026-07-16 复审修正项回写 | 是，首要依据 |
| [LOCAL_CONNECT_PROTOCOL_V4.md](LOCAL_CONNECT_PROTOCOL_V4.md) | 当前 Android V4 聊天/Profile/文件帧格式 | 是，但文中明确列出的安全缺口仍存在 |
| [HARDWARE_TEST_MATRIX.md](HARDWARE_TEST_MATRIX.md) | 只使用两台安卓手机和一台 Mac 的构建、安装和验收流程 | 是 |
| [PHASE0_BASELINE.md](PHASE0_BASELINE.md) | 原始快照、五类提交、构建记录与恢复命令 | 是，恢复依据 |
| [PHASE1_PROTOCOL_DEFENSE.md](PHASE1_PROTOCOL_DEFENSE.md) | 首批协议/内存防御范围、自动测试和两机兼容 smoke test | 是，阶段执行记录 |
| [PHASE1_BLE_PROFILE_PROGRESSIVE.md](PHASE1_BLE_PROFILE_PROGRESSIVE.md) | BLE 资料渐进加载、隐私安全诊断日志和两机头像验证 | 是，阶段执行记录 |
| [PHASE1_BLE_LIFECYCLE_LINT.md](PHASE1_BLE_LIFECYCLE_LINT.md) | BLE 单扫描租约、advertiser 恢复策略、lint 清零与两机检查 | 是，阶段执行记录 |
| [PHASE2_CORE_UI.md](PHASE2_CORE_UI.md) | 样例级 Profile/Radar/Chat、真实 Voice waveform、统一 Diagnostics、构建记录与 K70/Mi10 验收步骤 | 是，阶段执行记录；真机验收待完成 |
| [CLAUDE_AUDIT_REVIEW_AND_GROWTH.md](CLAUDE_AUDIT_REVIEW_AND_GROWTH.md) | Claude 2026-07-15 对主审计的逐条复审、Roadmap/增长建议，以及 Codex（codex_gpt-5）的二次代码核验；修正项已于 2026-07-16 回写主审计与协议文档 | 复审意见；与主审计冲突时以代码证据为准 |
| [../local-connect-showcase.html](../local-connect-showcase.html) | Claude 2026-07-16 生成的对外单文件展示页（含深/浅两张长图 PNG）；能力徽章口径与主审计一致（已实现/原型/规划中） | 对外材料，不作为工程事实依据 |

## 历史文档

历史文件集中在 [old/README.md](old/README.md)。保留它们是为了追溯设计和故障演进，不应从其中复制旧架构回当前实现。

使用规则：

1. 判断“现在代码是什么状态”，先读 `CURRENT_STATE_AND_AUDIT.md`。
2. 修改聊天/Profile/文件协议时，同步更新 `LOCAL_CONNECT_PROTOCOL_V4.md`。
3. 声称某项“完成”前，按 `HARDWARE_TEST_MATRIX.md` 在两台手机上交换角色验证。
4. `old/` 中出现的“已修复”只代表当时的构建或局部测试，不自动继承为当前验收结果。
