[English](PHASE0_BASELINE.md) | **简体中文**

# Phase 0：可恢复基线

固定时间：2026-07-16（America/Chicago）。

## 恢复点

- 原始基线：`master-3` 的 `a0964cf`。
- Phase 0 前完整工作树快照：`backup/pre-phase0-20260716` / `e54d79d`。
- 分类后的开发线：`phase0/recoverable-baseline`。

## 分类提交

| 类别 | Commit | 验证 |
| --- | --- | --- |
| Pairing / Security | `90ad14c` | assemble 通过；lint 0 error；unit test `NO-SOURCE` |
| Profile / Media | `cb577ae` | assemble 通过；lint 0 error；unit test `NO-SOURCE` |
| UI | `675825e` | assemble 通过；lint 0 error；unit test `NO-SOURCE` |
| Presence | `4648e34` | assemble 通过；lint 0 error；unit test `NO-SOURCE` |
| Docs / Tests | 对应文档提交 | assemble 通过；lint 0 error；unit test `NO-SOURCE` |

每个产品提交都从独立临时 worktree 验证，后续未提交文件不会影响结果。`NO-SOURCE` 只表示当时没有测试源，不能当作测试覆盖率。

```zsh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew assembleDebug
git worktree add ../Local-Connect-pre-phase0 backup/pre-phase0-20260716
```

备份分支只用于恢复和审阅，不在其上继续开发。
