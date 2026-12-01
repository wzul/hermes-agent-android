# Hermes Agent — native Android client over SSH

A native Android app (Kotlin, no WebView) that drives a self-hosted
[Hermes Agent](https://github.com/NousResearch/hermes-agent) **purely over SSH**.

```
phone                                  your server
┌──────────────────────┐    SSH :22   ┌───────────────────────────────┐
│ native chat UI       │─────────────▶│ sshd                          │
│  one exec per turn   │              │   hermes chat --format        │
│  reads JSONL events  │◀─────────────│     stream-json --oneshot     │
└──────────────────────┘   stdout     └───────────────────────────────┘
```

Nothing is enabled or exposed on the host: no `api_server`, no port forward,
no dashboard. If you can `ssh` in and run `hermes`, the app works.

## Why not "compile Hermes into an APK"

Hermes is a Python agent with a full tool runtime (shell, files, MCP, browser).
There is no Android-native build of it, and the Termux package does not run
today. Shipping the *agent* to the phone would also put your model keys,
skills and memory on the device. This app keeps the agent on the server and
uses the phone as a fast native terminal.

## How a turn works

| Step | Command |
|---|---|
| resolve binary | `sh -lc 'command -v hermes \|\| command -v hermes-agent'` |
| one turn | `hermes chat --format stream-json --oneshot --query-file -` (+ `--resume <id>`, `--in <dir>`) |
| session list | `hermes sessions list --limit 40` |
| history | `hermes sessions export --session-id <id> --format jsonl -` |

The prompt is written to the command's **stdin**, never interpolated into the
shell, so quotes, `$(…)` and backticks in a message stay literal.

Events on stdout (one JSON object per line):

```json
{"type":"system","subtype":"init","model":""}
{"type":"text","text":"P"}
{"type":"tool_use","name":"terminal","input":{"command":"…"}}
{"type":"tool_result","name":"terminal","output":"…","is_error":false}
{"type":"result","session_id":"local-…","exit_code":0,"text":"…","tokens":{…}}
```

The app renders `text` deltas as a streaming bubble, `tool_use`/`tool_result`
as tool cards, and takes the session id from `system`/`result` so the next
message resumes the same conversation.

## Security properties (read this)

- **Credentials** — SSH password or private key in `EncryptedSharedPreferences`
  (AES256-GCM, Android Keystore). Never logged, never written to a file.
- **Host key pinning (TOFU, per `host:port`)** — enforced inside JSch's
  `HostKeyRepository` during key exchange, so a swapped server key is refused
  *before* the password is sent. `StrictHostKeyChecking` must be `yes` once a
  pin exists: with `no`, JSch accepts a changed key even when the repository
  says `CHANGED` (verified — see below).
- **Dangerous commands run WITHOUT prompting in this mode.** A one-shot SSH
  turn is a non-interactive, non-gateway context, and Hermes' approval gate
  auto-approves there by design (`tools/approval.py`, `_run_approval_gate`:
  no CLI / gateway / ask bridge → auto-approve, logged as
  "AUTO-APPROVED dangerous command in non-interactive non-gateway context").
  The app cannot offer the inline approval card the HTTP API has. If you need
  approvals, that is the `api_server` transport, not SSH.
- Only `INTERNET` (plus notification/FGS) permissions. No analytics, no
  Firebase.

## What it looks like

Rendered from the real layouts by `./gradlew testDebugUnitTest` (Robolectric
native graphics — no mockups, no device needed):

| Chat | Settings |
|---|---|
| ![chat](docs/screenshots/main.png) | ![settings](docs/screenshots/setup.png) |

Palette is the shipped Hermes dark theme (`ui-tui/src/theme.ts`, `DARK_SEEDS`):
`#101014` background, `#1A1A2E` surface, `#333355` active row, `#FFBF00` accent,
`#FFF8DC` text, `#CD7F32` border. The launcher icon and header mark are the
Nous/Hermes artwork from the agent repo's `assets/`.

## Build

CI builds it — no local Android toolchain needed:

- every push to `main` (and every PR) → workflow **android** builds and uploads
  the APK as the `hermes-agent-android-debug` artifact;
- push a tag `v*` → the APK is attached to a GitHub Release.

Locally, if you want it:

```bash
echo "sdk.dir=$ANDROID_SDK_ROOT" > local.properties
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
```

`minSdk 37`, `targetSdk 37`, `compileSdk 37` — **Android 17 and above only**;
Android 16 and older cannot install the APK. Toolchain: AGP 9.5.3 (built-in
Kotlin, no `kotlin-android` plugin), Gradle 9.9.3, JDK 21.

| Dependency | Version |
|---|---|
| androidx.core:core-ktx | 1.19.1 |
| androidx.appcompat | 1.8.0 |
| com.google.android.material | 1.14.0 |
| androidx.recyclerview | 1.4.0 |
| androidx.activity | 1.13.0 |
| androidx.lifecycle | 2.11.1 |
| androidx.security:security-crypto | 1.1.0 |
| kotlinx-coroutines-android | 1.11.0 |
| com.github.mwiede:jsch | 2.28.8 |
| org.bouncycastle:bcprov-jdk18on | 1.87 (EdDSA support — jsch's POM declares no deps) |
| io.noties.markwon:core | 4.6.2 (archived upstream — last release) |
| org.robolectric (tests) | 4.18.1 |

## Using it

1. Settings: host, SSH port, user, password *or* private key (+ passphrase),
   optional working dir. If the host runs the usual `PasswordAuthentication no`,
   tap **Generate a key on this phone**, copy the public key, and append it to
   `~/.ssh/authorized_keys` on the server.
2. **Test** — connects, resolves `hermes`, prints its version, lists sessions.
3. **Save & connect** — pins the host key on first contact and shows the
   SHA-256 fingerprint; later connections must present the same key
   (reset per endpoint in Settings if you rebuilt the server deliberately).
4. Chat. The drawer lists real `hermes sessions list` entries; opening one
   exports its transcript and resumes it on the next message. While a turn
   runs a foreground notification keeps the process (and the run) alive.

## Signing

CI signs with one stable key from repository secrets
(`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
`ANDROID_KEY_PASSWORD`), so a new APK installs over the previous one. Earlier
builds used the runner's throwaway debug key, which is why the first install of
a stably-signed build still needs one uninstall. Keep a copy of that keystore:
losing it means no future update can be installed over the app.

## Verified

- `./gradlew assembleDebug` → BUILD SUCCESSFUL (`0.2.0`, debug APK).
- **Transport**, against a real OpenSSH server with the same JSch build the app
  ships (`tools/ssh-exec-check/ExecTest.java`):
  - resolves `/usr/local/bin/hermes` over `sh -lc`;
  - streams JSONL progressively — `system/init` at 7.3 s, `text` deltas at
    11.4 s, `result` at 13.9 s (not buffered to the end);
  - exit status retrieved correctly (polled after EOF; a naive read returns
    `-1`, which would hide failed turns — fixed, verified with `exit 7`).
- **Pinning**, same harness: no pin → connects and pins; matching pin →
  connects; changed server key → `HostKey has been changed` during KEX, no auth
  attempt.
- **CLI contract**: `hermes chat --format stream-json --oneshot --query-file -`
  answers, returns `session_id`, and `--resume <id>` keeps context (verified by
  asking a follow-up question in the resumed session).

## Not built yet

- Image/file attachments.
- Kanban, cron, skills and memory screens.
- Multiple connection profiles.
- Live token/cost readout (tokens are in the `result` envelope, not yet shown).