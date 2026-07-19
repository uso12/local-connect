**English** | [简体中文](START_FROM_SCRATCH.zh-CN.md)

# Local Connect: start from scratch

> **Status:** current entry point for a clean machine, terminal, or coding session. Updated July 19, 2026.
>
> Code and [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.md) take precedence over planning documents.

## 1. Know the boundaries

The currently available hardware is a Redmi K70 Ultra, a Xiaomi Mi 10, and one Mac. Confirm live ADB serials every time; historical values are `BU9HLF59DETKY94H` and `e3613b9f`.

There are two independent paths:

```text
Offline-first P2P
Android A ← BLE discovery → Android B
Android A ← Wi-Fi Direct/LAN + TCP → Android B

Optional AI, after explicit consent
Android → Local Connect gateway → OpenAI
```

If AI or internet access is unavailable, nearby discovery, connection, chat, and manual Profile editing must continue to work.

## 2. Open and inspect the repository

```zsh
cd "/Users/richardy/Documents/Doc/Side Project/Local Connect"
git status -sb
```

Preserve unrelated user changes. Do not use destructive reset commands to obtain a clean tree.

## 3. Configure the Mac environment

```zsh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"

java -version
adb version
python3 --version
```

`local.properties` must point to this Mac's Android SDK. The development gateway uses only the Python 3 standard library.

## 4. Establish an automated baseline

```zsh
python3 tools/ai-proxy/test_server.py

JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
  ./gradlew testDebugUnitTest assembleDebug lintDebug --continue
```

The debug APK appears at `app/build/outputs/apk/debug/app-debug.apk`. Automated success proves compilation and tested invariants, not two-device behavior.

## 5. Start the development AI gateway safely

The provider key must exist only in the gateway process environment. Never put it in the APK, Gradle properties, repository files, screenshots, or logs.

```zsh
export OPENAI_API_KEY="$(python3 -c 'import getpass; print(getpass.getpass("OpenAI API key (hidden): "))')"
export PORT=8787
python3 tools/ai-proxy/server.py
```

In another terminal:

```zsh
curl http://127.0.0.1:8787/health
```

Restart the Python process after changing gateway code. The old process does not reload automatically.

## 6. Build with the loopback endpoint

The URL is a build-time setting:

```zsh
./gradlew assembleDebug \
  -PLOCAL_CONNECT_AI_BASE_URL=http://127.0.0.1:8787
```

Release builds reject plain HTTP. A production release requires an app-owned HTTPS gateway with authentication, durable quotas, monitoring, and reviewed data policies.

## 7. Connect and install both phones

```zsh
ADB="$ANDROID_HOME/platform-tools/adb"
APK="app/build/outputs/apk/debug/app-debug.apk"

"$ADB" devices -l
"$ADB" -s BU9HLF59DETKY94H reverse tcp:8787 tcp:8787
"$ADB" -s e3613b9f reverse tcp:8787 tcp:8787

"$ADB" -s BU9HLF59DETKY94H install -r "$APK"
"$ADB" -s e3613b9f install -r "$APK"
```

If Mi 10 returns `INSTALL_FAILED_USER_RESTRICTED`, copy the APK and install it from the phone's file manager:

```zsh
"$ADB" -s e3613b9f push "$APK" /sdcard/Download/LocalConnect-debug.apk
```

Recreate `adb reverse` after USB, ADB, or device restarts.

## 8. Verify the AI language contract

The Android request contains exactly:

```json
{
  "task": "profile_draft",
  "notes": "user-entered notes",
  "tone": "warm",
  "output_language": "en"
}
```

`output_language` is `en` or `zh-Hans` and follows the active app locale, not the language of the notes. Test both cross-language cases on each phone:

1. English UI with Chinese notes must return English output.
2. Simplified Chinese UI with English notes must return Simplified Chinese output.
3. Canceling first consent must send no request.
4. Applying suggestions must not save the Profile automatically.
5. A stopped gateway must produce an actionable error while manual editing remains available.

## 9. Run the P2P smoke test

1. Enable discovery and leave both phones on Nearby.
2. Confirm each phone displays the other once.
3. A requests B; B accepts; exchange text and one media item.
4. Disconnect and repeat with B as the initiator.
5. Tap simultaneously once and verify arbitration produces only one connection flow.
6. Confirm nearby/Wi-Fi state recovers after leaving chat.

Use [HARDWARE_TEST_MATRIX.md](HARDWARE_TEST_MATRIX.md) for the full numbered acceptance cases and evidence requirements.

## 10. Troubleshooting

| Symptom | Check first |
| --- | --- |
| Gateway reports a missing provider key | Export the key in the same terminal that starts Python; never print it |
| Gateway returns HTTP 400 | Rebuild Android and restart the gateway so both use the same schema |
| Phone cannot reach AI | Check `/health`, `adb reverse --list`, and the endpoint baked into the APK |
| Mi 10 blocks ADB install | Install the copied APK manually or enable MIUI USB installation |
| ADB loses a phone | Unlock, reconnect a data cable, accept authorization, then recreate reverse |
| AI output uses the wrong language | Inspect `output_language`, restart the gateway, and use opposite-language notes |

## 11. Finish a work session

```zsh
git diff --check
git status -sb
```

Record automated results separately from hardware results. Update the audit/matrix when engineering facts change, update the relevant guide when an operation changes, and register every new document in both languages in [README.md](README.md).
