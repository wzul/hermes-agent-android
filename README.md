# Hermes Agent — native Android client

A native Android app (Kotlin, no WebView) that talks to a self-hosted
[Hermes Agent](https://github.com/NousResearch/hermes-agent) over **one SSH
connection**. The app opens a loopback port forward to the gateway's
`api_server` and speaks its documented HTTP/SSE API on top of it.

```
phone                                   agent host
┌─────────────────────────┐   SSH :22   ┌──────────────────────┐
│ RecyclerView chat UI    │────────────▶│ sshd                 │
│  ↕ OkHttp + SSE         │             │   ↕ 127.0.0.1:8642   │
│ 127.0.0.1:<local port>  │◀────────────│ api_server (Hermes)  │
└─────────────────────────┘  forwarded  └──────────────────────┘
```

Nothing new is exposed to the internet: `api_server` stays bound to
`127.0.0.1` on the host, and the only door is SSH, which you already run.

## Why not "compile Hermes into an APK"

Hermes is a Python agent with a tool runtime (shell, files, MCP, browser).
There is no Android-native build of it — the Termux package is the closest
thing and it does not run today. Shipping the *agent* to the phone would also
mean the phone needs the model keys, the skills, the memory, and a way to reach
your servers. This app instead keeps the agent where the work is and makes the
phone a fast, native terminal for it.

## Requirements on the host

`api_server` must be enabled and bound to loopback. In `$HERMES_HOME/.env`:

```env
API_SERVER_ENABLED=true
API_SERVER_KEY=<at least 16 chars>
API_SERVER_HOST=127.0.0.1
API_SERVER_PORT=8642
```

Restart the gateway afterwards (config changes are inert until it restarts).
Verify on the host:

```bash
curl -s -H "Authorization: Bearer $API_SERVER_KEY" http://127.0.0.1:8642/health
```

If `ss -ltnp | grep 8642` shows nothing, the app will connect over SSH and
then report `API did not answer` — that is this step missing, not a broken app.

## Build

```bash
# JDK 17 + Android SDK 35
echo "sdk.dir=$ANDROID_SDK_ROOT" > local.properties
gradle assembleDebug          # or ./gradlew once a wrapper is generated
# app/build/outputs/apk/debug/app-debug.apk
```

`minSdk 26`, `targetSdk 35`. Dependencies: AppCompat/Material, JSch (mwiede
fork), OkHttp, Markwon. No Firebase, no analytics, no network permission beyond
`INTERNET`.

## Using it

1. **Settings**: host, SSH port, user, password *or* private key (+ passphrase),
   the API port (`8642`) and the API key from `$HERMES_HOME/.env`.
2. **Test** — proves SSH, the host key, the tunnel and the API in one go.
3. **Save & connect** — the app pins the host key on first contact and shows the
   SHA-256 fingerprint. Every later connection must present the same key.
4. Chat. Sessions live in the drawer; `New chat` starts a fresh one. While a turn
   runs, a foreground notification keeps the SSE stream (and the run) alive when
   you leave the app.

Dangerous-command approvals arrive as an inline card with the agent's own
choices (`once`, `session`, `always`, `deny`).

## Security notes

- **Credentials** live in `EncryptedSharedPreferences` (AES256-GCM, Android
  Keystore). Nothing is written to logs or files.
- **Host key pinning (TOFU, per `host:port`)**, enforced inside JSch's
  `HostKeyRepository` during key exchange — so a swapped key refuses the
  connection *before* the password is sent. Reset per endpoint in Settings if
  you rebuild the server deliberately.
- **Cleartext HTTP is allowed only for `127.0.0.1`** via `network_security_config`.
- The API key travels inside the SSH tunnel, never over a public socket.

## Verified

- `gradle assembleDebug` — builds clean (`app-debug.apk`, ~8 MB).
- Tunnel behaviour tested against a real OpenSSH server with the same JSch
  build the app ships (`TunnelTest.java`, scratch harness):
  - no pin → connects, pins `SHA256:3rbH…`, `GET /health` returns 200 through the
    forwarded loopback port;
  - matching pin → connects, HTTP 200;
  - stale pin after the server key changed → `HostKey has been changed` during
    KEX, no auth attempt, HTTP never reached.
  - Ephemeral local port (`setPortForwardingL(..., 0, ...)`) binds an OS-assigned
    port, so the app never collides with something already on 8642 on the phone.

## Not built yet

- Image/file attachments (input and output media).
- Kanban, cron and skill screens.
- Multi-profile switching (one connection profile at a time).
- Token/cost readout per turn (`usage` is parsed server-side but not shown).
