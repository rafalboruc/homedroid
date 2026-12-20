# HomeDroid HARS AI — architecture and implementation status

Status: **implemented Android/Fedora HTTP tool bridge plus authenticated HAI1 UDP participant heartbeat.** Android-originated NODE command execution, coordinator election/fencing, failover state reconciliation, and actuator control are not established by this change.

Last reviewed: 2026-12-18
Source of truth: `main` in `rafalboruc/homedroid`. HARS-LAB server and NODE firmware are a separate repository/runtime and must be checked independently.

## 1. Purpose and separation

HomeDroid exposes three distinct AI surfaces:

1. **Regular AI** — local conversational assistant; it does not inherit HARS or MCP system tools.
2. **MCP** — Android/HomeDroid system-tool interface, with its own tool catalogue and write-permission controls.
3. **HARS AI** — separate HARS-facing assistant surface. It uses the local Android model for reasoning, but obtains HARS tool definitions from Fedora and forwards signed tool calls to Fedora for validation and execution.

Do not merge these tool sets or permissions. HARS AI is not a second Android system administrator, and it does not own the HARS-LAB tool registry.

## 2. Current Android ↔ Fedora boundary

### Android / HomeDroid

`HarsAi` is the HARS-specific client and lifecycle owner.

- Sends the Android AI heartbeat to the configured HARS-LAB host.
- Polls for queued Android AI tasks and processes them using the existing local AI runtime.
- Fetches the current HARS tool catalogue from Fedora for interactive HARS AI and queued tasks; Android does not maintain a duplicate static HARS catalogue.
- Converts the validated Fedora catalogue into model function definitions.
- Forwards each tool invocation to Fedora with an HMAC signature, timestamp, registered Android device ID, and one-time nonce.
- Records tool invocation outcomes in the HARS AI audit log.
- Does not create raw CAN/Wi-Fi frames, directly operate NODE GPIO, or execute arbitrary shell commands as HARS tools.

The Android client uses fixed HARS-LAB endpoint paths and validates the host, port, response size, and response structure. It is not a general-purpose URL-fetch tool.

### Fedora / HARS-LAB

Fedora is authoritative for the HARS AI tool catalogue, argument schemas, validation, safety policy, and execution.

The Android client uses:
- `POST /api/android-ai/tools/catalog`
- `POST /api/android-ai/tools/call`

These are authenticated tool-gateway requests. They are distinct from the GET-only observer endpoints used for status, nodes, readings, and event snapshots.

The current Android parser requires:
- `ok=true`;
- `execution_side=FEDORA`;
- actuator control reported disabled;
- a bounded catalogue of valid, unique tool names;
- object parameter schemas;
- side-effect classification limited to `none` or `diagnostic_network_traffic_only`.

Fedora remains responsible for enforcing its own authentication, replay protection, tool allowlist, and argument validation. Android-side checks do not replace server-side enforcement.

## 3. Observation and diagnostic permissions

The implementation distinguishes passive observations from diagnostics that can generate network traffic.

- HARS node status and reading calls are classified as observations.
- Diagnostic operations that can generate bounded CAN/Wi-Fi diagnostic traffic are marked as requiring the user's explicit **Allow write** permission.
- The permission is checked when tools are exposed and re-checked immediately before a queued task forwards a call.
- A separate execution-time intent gate permits `run_diagnostic` and `run_diagnostic_sequence` only when the current HARS AI message/task explicitly contains a test or diagnostic term and names a HARS target (`SORTOWNIK`, `ZASYP`, `FEDORA`, all nodes, or the supported `choinka` target). Generic requests such as “check the status of ZASYP” do not authorize active diagnostics. Negated requests (for example, “do not test ZASYP”) and past-tense reports (for example, “I tested ZASYP yesterday”) do not grant diagnostic intent.
- The intent gate is enforced in both interactive HARS AI and queued Android AI task execution; model prompt wording is not treated as an authorization boundary.
- Disabling the permission prevents the diagnostic call; it does not turn a diagnostic into a passive read.
- Physical actuator control remains disabled and is rejected if Fedora reports it enabled.

### Single-observation rule

`HarsLabCore.NodeObservationGuard` enforces at most one `get_node_status` or `get_node_reading` attempt per NODE during one HARS AI request.

- The guard is shared by the HARS AI interactive and queued-task execution paths.
- A failed attempt consumes that NODE's allowance; the model must report the failure rather than retry through another observation endpoint.
- `ALL` atomically consumes the allowance for both `SORTOWNIK` and `ZASYP`.
- Empty or unknown NODE names are rejected.
- Other tools, including diagnostic catalogue access, are not NODE observations and do not consume this allowance.
- This is a per-request guard, not a global rate limiter across separate user requests.

The MCP agent loop can run multiple tool rounds. The single-observation rule is enforced separately from the agent's round limit.

## 4. HARS-LAB observer endpoints

`HarsLabCore` constrains observer requests to known paths, including:

- `GET /api/status`
- `GET /api/events`
- `GET /api/protocol/status`
- `GET /api/protocol/events`
- `GET /api/nodes`
- `GET /api/nodes/{SORTOWNIK|ZASYP}`
- allowlisted node reading paths under `/api/nodes/{node}/readings/{reading}`

Diagnostic execution uses separate, constrained POST endpoint builders for:
- `/api/diagnostics/run`
- `/api/diagnostics/sequence`

Those diagnostic routes must not be added to the observer's GET-only allowlist. The authenticated Android AI tool gateway is a separate POST interface and is not an unrestricted proxy to these routes.

## 5. MCP separation

MCP file listing and text reads resolve the requested path and also check the resolved in-root target for hidden dot-paths, so a visible symlink cannot be used to list or read a hidden SSH-home location.

The Android MCP catalogue in `McpCore` describes HomeDroid system tools such as phone status, service listing/logs, network information, and controlled service operations. Its write tools retain their own MCP permission/approval semantics.

HARS AI uses the Fedora-published HARS catalogue through `HarsAi`; it must not silently add Fedora tools to the ordinary MCP system-tool chat or expose Android system tools as Fedora NODE commands.

Changes to regular AI or the Android MCP catalogue require separate review from HARS AI changes.

## 6. Implemented safety properties

- Fedora owns HARS tool definitions and execution.
- Tool requests are authenticated with HMAC and one-time nonces.
- Android accepts only a bounded Fedora catalogue and rejects a catalogue that reports actuator control enabled.
- Tool names and argument schemas are validated; unsupported side-effect classes are rejected.
- Diagnostic network side effects require the explicit permission and a final execution-time check.
- One live status/reading observation per NODE is allowed per HARS AI request, including failed attempts.
- Observer URLs are constrained to fixed paths; arbitrary URL fetch and arbitrary shell execution are not exposed as HARS tools.
- HARS tool calls are audited on Android; Fedora remains responsible for its own server-side audit and enforcement.

These controls do not establish that the Fedora service or NODE firmware currently deployed on a particular machine is up to date. Runtime deployment must be verified separately.

## 7. Authenticated HARS UDP participant presence

HomeDroid sends an HAI1 v1 signed heartbeat to the HARS-LAB UDP participant listener
(default port 4211), independently of the HTTP task/tool gateway.

- HAI1 is a companion participant frame, not an HLNK NODE envelope.
- The stable `homedroid-...` device ID is the participant identity; it never claims
  a NODE HWID or CAN address.
- Every datagram carries a timestamp, fresh nonce, local model/state, app version and
  HMAC-SHA256 using the paired Android AI secret.
- HomeDroid accepts only an acknowledgement signed with the same secret and bound to
  the same device ID and nonce.
- mDNS continues to locate the Fedora session; UDP authentication, not the advertised
  address, confirms the participant endpoint.
- HTTP remains the existing task/tool gateway during this transport migration.

HAI1 presence does not itself grant coordinator authority or physical actuator access.
Those require the coordinator lease/fencing protocol and NODE-side authorization.

## 8. Not established by this implementation

The following design goals must not be described as completed without separate implementation and acceptance evidence:

- A shared diagnostic `runId` and normalized event contract spanning Android and Fedora.
- Live TX/RX/acknowledgement mirroring from a single Protocol Testbench event stream into both UIs.
- A general mock/real diagnostic executor framework in HomeDroid.
- Automatic multi-step "Test ZASYP" orchestration beyond the tools and bounded sequences actually published by Fedora.
- Any physical actuator operation, GPIO control, firmware update, or unrestricted process control.

The GET event endpoints provide observer data, but their existence alone does not prove a correlated live diagnostic-run stream.

## 9. Verification guidance

For a code change affecting this boundary, verify on the ThinkPad from the exact branch under review:

```bash
node --test tests/*.test.cjs
./gradlew testDebugUnitTest
./gradlew lintDebug
./gradlew assembleDebug
tools/verify-production-apk.sh
```

Also inspect the changed-file diff and run `git diff --check`. Runtime acceptance against Fedora and real NODEs is a separate test; do not infer it from Android unit tests or an APK build.

Do not install an APK on the test phone unless explicitly requested.

## 10. Change-control rules

- Keep HARS AI changes isolated from regular AI, Android MCP, and RouterCore unless a task explicitly requires otherwise.
- Keep HomeDroid and HARS-LAB as separate repositories; changes to Fedora server or NODE firmware require their own review and verification.
- Use feature/documentation branches and PRs targeting `main`.
- Do not merge a PR until its diff has been reviewed and the relevant local verification has been completed.
