[English](README.md) | **简体中文**

# Local Connect 文档索引（短书目录）

> **文档状态：CURRENT / 当前唯一入口。**
> **建立时间：2026-07-15；最后更新：2026-07-19（新增从零入口与附录索引；AI Profile 输出语言改为严格跟随当前 App/系统语言）。**
> **已完成：** 根目录历史文档已分类；工程事实、阶段执行记录、产品/商业规划、操作手册、附录和对外材料各有唯一入口。
> **未完成：** 威胁模型、完整 BLE GATT/UserProfile schema、发布手册仍需在实现相应功能时补齐。
> **已舍弃或暂停：** iOS/HarmonyOS 实施、旧 V3/V4 逐轮计划、旧单人卡片栈 UI 方向不再放在当前文档区。

## 零、从零开始

| 文档 | 一句话用途 |
| --- | --- |
| [START_FROM_SCRATCH.md](START_FROM_SCRATCH.zh-CN.md) | 新机器、新终端、新 AI coding session 的完整构建/运行/双机验收入口 |
| [APPENDIX_INDEX.md](APPENDIX_INDEX.zh-CN.md) | 当前事实、代码入口、AI contract、命令、产物与历史归档索引 |

## 一、工程事实（判断"代码现在是什么状态"从这里开始）

| 文档 | 一句话用途 | 是否当前事实 |
| --- | --- | --- |
| [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.zh-CN.md) | 项目完成度、风险与实施顺序；合并审计 + 复审修正回写；**首要依据** | 是 |
| [LOCAL_CONNECT_PROTOCOL_V4.md](LOCAL_CONNECT_PROTOCOL_V4.zh-CN.md) | 当前 Android V4 聊天/Profile/文件帧格式；安全缺口在文中如实列出 | 是 |
| [HARDWARE_TEST_MATRIX.md](HARDWARE_TEST_MATRIX.zh-CN.md) | 只用 K70 Ultra + Mi 10 + Mac 的构建、安装与两机验收流程 | 是 |

## 二、阶段执行记录（按时间顺序）

| 文档 | 一句话用途 |
| --- | --- |
| [PHASE0_BASELINE.md](PHASE0_BASELINE.zh-CN.md) | 原始脏树快照、五类提交拆分、构建记录与恢复命令 |
| [PHASE1_PROTOCOL_DEFENSE.md](PHASE1_PROTOCOL_DEFENSE.zh-CN.md) | 首批协议/内存防御（帧上限、有界读取、schema 校验）与自动测试 |
| [PHASE1_BLE_PROFILE_PROGRESSIVE.md](PHASE1_BLE_PROFILE_PROGRESSIVE.zh-CN.md) | BLE 资料渐进加载、隐私安全诊断日志、两机头像验证 |
| [PHASE1_BLE_LIFECYCLE_LINT.md](PHASE1_BLE_LIFECYCLE_LINT.zh-CN.md) | BLE 单扫描租约、advertiser 恢复策略、lint 清零 |
| [PHASE2_CORE_UI.md](PHASE2_CORE_UI.zh-CN.md) | 样例级 Profile/Radar/Chat、真实 Voice waveform、统一 Diagnostics；真机验收待完成 |

## 三、产品与商业规划（规划意图，不是工程事实）

| 文档 | 一句话用途 |
| --- | --- |
| [AI_FEATURES_SPEC.md](AI_FEATURES_SPEC.zh-CN.md) | 交给 AI 编码代理执行的功能规格：AI Profile Studio、破冰、相遇日记（按对端天数窗口共享）、举报裁判/陪审团；含 `AiGateway` 本地模型预留与成本控制 |
| [BUSINESS_COMPLIANCE_AND_MONETIZATION.md](BUSINESS_COMPLIANCE_AND_MONETIZATION.zh-CN.md) | 开发者责任对冲与分地区合规（美国/中国大陆/欧盟英国）、中国版存储转发架构与留存期限、1M 用户容量成本模型、广告变现（AdMob 与穿山甲/优量汇）与积分经济 |

使用规则：这两份是**规划文档**——描述"打算做什么/怎么做"，不描述"代码已是什么"；任何条目实现后，其工程事实以第（一）类文档和代码为准。商业文档中的法律条目均需律师确认后才可作为决策依据。

## 四、操作手册与诊断

| 文档 | 一句话用途 |
| --- | --- |
| [ADB_DEVICE_WORKFLOW.md](ADB_DEVICE_WORKFLOW.zh-CN.md) | Mac 上构建、安装、拷贝 APK 到两台测试机的速查手册 |
| [CONNECT_LATENCY_DIAGNOSIS.md](CONNECT_LATENCY_DIAGNOSIS.zh-CN.md) | 「连接为什么慢」全链路诊断：耗时在串行往返与固定延时，不在无线距离 |
| [AI_GATEWAY_SETUP.md](AI_GATEWAY_SETUP.zh-CN.md) | 安全 AI 网关 + Profile Studio 的数据边界、Mac 启动、两机安装与验收手册 |
| [APPENDIX_INDEX.md](APPENDIX_INDEX.zh-CN.md) | 操作手册之外的代码/contract/产物附录速查 |

## 五、对外材料

| 文档 | 一句话用途 |
| --- | --- |
| [../local-connect-showcase.html](../local-connect-showcase.html) | 单文件对外展示页（含深/浅长图 PNG）；能力徽章口径与主审计一致，不作为工程事实依据 |

## 六、历史文档

历史文件集中在 [old/README.md](old/README.zh-CN.md)。保留它们是为了追溯设计和故障演进，不应从其中复制旧架构回当前实现。

## 全局使用规则

1. 判断"现在代码是什么状态"，先读 `CURRENT_STATE_AND_AUDIT.md`。
2. 修改聊天/Profile/文件协议时，同步更新 `LOCAL_CONNECT_PROTOCOL_V4.md`。
3. 声称某项"完成"前，按 `HARDWARE_TEST_MATRIX.md` 在两台手机上交换角色验证。
4. 规划文档（第三类）落地后，工程事实回写第一类文档；两类冲突时以代码证据为准。
5. `old/` 中出现的"已修复"只代表当时的构建或局部测试，不自动继承为当前验收结果。
6. 新增文档必须在本索引登记一行"一句话用途"，并归入上述类别之一。
