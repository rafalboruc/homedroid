# Fedora diagnostics in HomeDroid HARS AI

Status: implementation in progress; read-only host diagnostics only.

## Ownership and route

The Android HARS AI agent discovers Fedora-owned tools from the authenticated Fedora tool catalogue and invokes them through the fixed HARS-LAB API routes:

- `POST /api/android-ai/tools/catalog`
- `POST /api/android-ai/tools/call`

HomeDroid does not execute Fedora shell commands and does not infer Fedora measurements from Android-local state. The returned source and collection metadata are preserved in the tool result.

The Fedora catalogue uses the `hars.fedora.*` namespace. It is separate from Android system tools and from physical NODE tools.

## Initial catalogue

- `hars.fedora.status.get`
- `hars.fedora.cpu.get`
- `hars.fedora.memory.get`
- `hars.fedora.thermal.get`
- `hars.fedora.storage.get`
- `hars.fedora.network.get`
- `hars.fedora.services.list`
- `hars.fedora.logs.get`
- `hars.fedora.hars.get`
- `hars.fedora.nodes.list`
- `hars.fedora.diagnostics.run`

The full diagnostics tool requires an explicit request to run Fedora diagnostics. Individual read-only telemetry tools can be used for ordinary status questions.

## Authentication

HomeDroid signs every catalogue and tool call using HMAC-SHA256. The signed canonical fields include action, timestamp, Android device ID, one-time nonce, exact tool identifier, call marker and SHA-256 of canonical arguments. Fedora rejects invalid signatures, stale timestamps, replayed nonces, malformed device IDs and requests when the server token is not configured.

The exact same random token (32–256 characters) must be configured as HomeDroid's HARS Android AI token and in Fedora's protected `HARS_ANDROID_AI_TOKEN` process environment. Never commit or log it. Do not pass it on a process command line.

## Safety and data handling

- All tools in the initial catalogue are read-only and report `side_effects: none`.
- CPU process summaries contain bounded process names/PIDs, resident memory and cumulative CPU time; they do not expose process command lines or environments.
- Logs are limited to allow-listed HARS units, at most 100 lines and 16 KiB, with common credential patterns redacted.
- Network output contains host interfaces, addresses and IPv4 routes.
- Missing sensors and unavailable system services remain explicit; they are not replaced with guessed values.
- NODE registry observations are never promoted to authenticated identity. HARS LINK v1 does not provide cryptographic NODE authentication.
- No arbitrary shell, arbitrary path access, service restart, configuration change, update, shutdown, NODE command or actuator tool is exposed.

## Validation

The Fedora Python unit tests are in `lab/web/test_fedora_tools.py`. Android parser, namespace and signature tests are in `app/src/test/java/dev/homedroid/HarsLabCoreTest.kt`.

Build and runtime validation must be reported separately. The Fedora service must be deployed with its protected token environment and the Android app must be configured with the matching token before end-to-end testing.
