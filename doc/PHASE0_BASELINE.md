**English** | [简体中文](PHASE0_BASELINE.zh-CN.md)

# Phase 0 Recoverable Baseline

Fixed on 2026-07-16 (America/Chicago).

## Recovery points

- Original base: `a0964cf` on `master-3`.
- Exact pre-Phase 0 working-tree snapshot: `e54d79d` on
  `backup/pre-phase0-20260716`.
- Reorganized development line: `phase0/recoverable-baseline`.

The snapshot intentionally includes every tracked change and untracked file that was present at
the start, including macOS metadata. The reorganized line ignores `.DS_Store` but otherwise
reconstructs the same application and documentation sources through categorized commits.

## Categorized commits

| Category | Commit | Verification |
| --- | --- | --- |
| Pairing / Security | `90ad14c` | assemble PASS; lint PASS (0 errors); unit tests NO-SOURCE |
| Profile / Media | `cb577ae` | assemble PASS; lint PASS (0 errors); unit tests NO-SOURCE |
| UI | `675825e` | assemble PASS; lint PASS (0 errors); unit tests NO-SOURCE |
| Presence | `4648e34` | assemble PASS; lint PASS (0 errors); unit tests NO-SOURCE |
| Docs / Tests | this commit | assemble PASS; lint PASS (0 errors); unit tests NO-SOURCE |

Every product commit was verified from a temporary worktree created from that commit's staged
tree, so later uncommitted files could not affect the result. Verification used Android Studio JBR
21.0.10 and:

```bash
./gradlew assembleDebug lintDebug testDebugUnitTest --continue
```

`testDebugUnitTest` reports `NO-SOURCE`; this is recorded explicitly and is not treated as test
coverage.

## Rebuild and restore

Build the current debug APK:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew assembleDebug
```

The APK is produced at `app/build/outputs/apk/debug/app-debug.apk`.

Inspect the exact original snapshot without moving the active branch:

```bash
git worktree add ../Local-Connect-pre-phase0 backup/pre-phase0-20260716
```

Remove that inspection worktree when finished:

```bash
git worktree remove ../Local-Connect-pre-phase0
```

Do not develop on the backup branch; it is a recovery reference.
