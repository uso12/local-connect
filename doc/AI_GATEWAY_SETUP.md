**English** | [简体中文](AI_GATEWAY_SETUP.zh-CN.md)

# Secure AI gateway and Profile Studio guide

> **Status:** current operating guide for the AI MVP. Updated July 19, 2026.
>
> K70 completed one real provider request and review/non-save checks. Mi 10, both cross-language directions, the complete A1–A5 matrix, and production deployment remain open.

## Security boundary

```text
ProfileActivity
  └─ notes + tone + active app language, after explicit consent
       └─ Android AiGateway
            └─ Debug: adb reverse → Mac 127.0.0.1:8787
                 └─ Local gateway (provider key exists only here)
                      └─ OpenAI Responses API (strict schema, store=false)
```

- The APK contains a gateway base URL, never a provider key.
- Release accepts HTTPS only. Debug plain HTTP is limited to `127.0.0.1`, `localhost`, or `::1`.
- Requests exclude the full Profile, photos, recordings, chat, Bluetooth addresses, and stable P2P peer ID.
- Android and the gateway reject unknown fields, oversized values, invalid prompt keys, and oversized responses.
- The phone's 10-attempt daily ledger is a UX control. The development gateway also keeps process-local per-client and global limits; neither is production billing security.
- Gateway logs record request ID, task, status, and latency, not notes or model output.

## Start the Mac development gateway

No third-party Python package is required.

```zsh
export OPENAI_API_KEY="$(python3 -c 'import getpass; print(getpass.getpass("OpenAI API key (hidden): "))')"
python3 tools/ai-proxy/server.py
```

Optional settings:

```zsh
export OPENAI_PROFILE_MODEL=<supported-model>
export PORT=8787
python3 tools/ai-proxy/server.py
```

Health check:

```zsh
curl http://127.0.0.1:8787/health
```

Expect `providerConfigured:true` when the key is available. Restart the process after editing `server.py`.

## Build, reverse, and install

The URL is compiled into the APK:

```zsh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"

./gradlew assembleDebug \
  -PLOCAL_CONNECT_AI_BASE_URL=http://127.0.0.1:8787
```

```zsh
ADB="$ANDROID_HOME/platform-tools/adb"
APK="app/build/outputs/apk/debug/app-debug.apk"

"$ADB" devices -l
"$ADB" -s BU9HLF59DETKY94H reverse tcp:8787 tcp:8787
"$ADB" -s e3613b9f reverse tcp:8787 tcp:8787
"$ADB" -s BU9HLF59DETKY94H install -r "$APK"
"$ADB" -s e3613b9f install -r "$APK"
```

Replace historical serials with the current `adb devices -l` values. Reverse mappings may disappear after USB, device, or ADB restarts.

## Profile Studio acceptance

1. Open My Profile and verify the AI card explains cloud processing and remaining attempts.
2. On first use, cancel consent and confirm no request is sent.
3. Consent, enter non-sensitive notes, and test warm/witty/direct tones.
4. English UI with Chinese notes must yield English; Chinese UI with English notes must yield Simplified Chinese.
5. Exclude and edit individual suggestions; excluded fields must preserve their old value.
6. Apply without saving, restart, and confirm suggestions were not persisted.
7. Apply and explicitly Save; normal Profile persistence/P2P sync should remain unchanged.
8. Stop the gateway or network; manual Profile editing must remain usable.
9. Revoke AI consent in Settings and confirm the next use asks again.

## Automated checks

```zsh
python3 tools/ai-proxy/test_server.py

JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
  ./gradlew testDebugUnitTest assembleDebug lintDebug assembleRelease --continue
```

The release output remains unsigned. Compilation is not proof of release readiness.

## Production gate

Before production, add:

- An app-owned HTTPS domain and deployed gateway.
- Anonymous short-lived authorization or platform attestation without unnecessary long-term tracking.
- Durable per-user/install/global budgets and alerts.
- Timeouts, concurrency limits, retry policy, audit events, and fault isolation without content logging.
- Reviewed privacy, retention, deletion, provider-data-control, and regional compliance policies.

Never commit a real provider key. If a key is ever exposed locally, rotate it even if Git history appears clean.
