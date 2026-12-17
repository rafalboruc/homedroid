# HomeDroid HARS-LAB observer and Fedora tool bridge

Status: **the initial observer slice is implemented and has since been extended by the HARS AI Fedora tool bridge.** This note records the observer boundary and its current constraints; it is not a complete HARS-LAB server or NODE firmware specification.

Last reviewed: 2026-12-18  
Current HomeDroid architecture and permission model: [HARS AI architecture and implementation status](homedroid-ai-hars-node.md).  
HARS-LAB server and NODE firmware: [separate repository](https://github.com/rafalboruc/HARS-LAB); verify its deployed revision independently.

## 1. Read-only observer surface

HomeDroid's `HarsLabCore` constrains GET observation requests to fixed paths and validates the response shape. The current allowlist includes:

- `GET /api/status`
- `GET /api/events`
- `GET /api/protocol/status`
- `GET /api/protocol/events`
- `GET /api/nodes`
- `GET /api/nodes/{SORTOWNIK|ZASYP}`
- allowlisted reading paths under `/api/nodes/{node}/readings/{reading}`

The Android client limits response bodies to 128 KiB, rejects redirects, uses bounded connection/read timeouts, and does not turn a tool argument into an arbitrary URL or path. The HARS AI architecture document is the source of truth for the current tool catalogue and execution boundary.

The configured monitor host may be an IP address or DNS/local hostname reachable from the phone. The client validates host syntax and port and constrains endpoint paths; it does not guarantee that a configured destination is private or trusted. Configure only a trusted HARS-LAB endpoint and protect the Fedora service with an appropriate network boundary.

## 2. Fedora-owned HARS AI tool gateway

The current HARS AI integration goes beyond the original two status/event tools:

- Android fetches the current HARS tool catalogue from Fedora through the authenticated `POST /api/android-ai/tools/catalog` endpoint.
- Android forwards signed tool calls to `POST /api/android-ai/tools/call`; Fedora remains authoritative for schemas, validation, policy and execution.
- Android heartbeat and queued-task exchange use separate authenticated Android AI endpoints.
- The catalogue is bounded and validated on Android. Unsupported side-effect classes are rejected; diagnostic tools that can generate network traffic require the explicit user permission and a final execution-time permission check.
- `NodeObservationGuard` permits at most one `get_node_status` or `get_node_reading` attempt per NODE in one HARS AI request. A failed attempt consumes that allowance; `ALL` consumes both NODE allowances atomically.

These authenticated POST routes are not part of the GET-only observer allowlist. The diagnostic POST endpoints `/api/diagnostics/run` and `/api/diagnostics/sequence` are also separate from passive observation and must never be treated as ordinary reads.

Authentication of the Android AI gateway must not be assumed to secure every other route exposed by the Fedora monitor. Verify the authentication and firewall behavior of the deployed HARS-LAB service independently; do not expose an unauthenticated observer service to an untrusted LAN or the public Internet.

## 3. Interpreting observations

The monitor's `source` / `source_mode` field is authoritative:

- `MOCK`: demonstration data; never describe it as real NODE traffic.
- `LIVE`: the Fedora monitor is observing live host traffic. Inspect individual CAN/Wi-Fi state and freshness before claiming a transport is active.
- `LIVE_UNAVAILABLE`: live capture is not available.

A host counter or an event snapshot alone does not prove that a particular NODE is currently reachable. Report stale, missing or unavailable readings as such; do not infer a live NODE state from old observations.

## 4. Deliberate limitations

- The Android app does not impersonate a HARS NODE, invent an eFuse-derived 48-bit NODE identity, or construct/transmit raw HARS LINK frames directly.
- Any diagnostic network traffic is requested through Fedora's published, bounded tool interface and is subject to the user's diagnostic permission. It is not a passive read.
- Physical actuator control, GPIO control and firmware updates are not established by this HomeDroid implementation.
- A GET event snapshot is not a correlated diagnostic-run stream. A shared `runId`, normalized cross-device event contract and live Protocol Testbench mirroring must not be described as implemented without separate evidence.

The NODE LINK command path and firmware authorization are owned by HARS-LAB. Do not infer that a Fedora tool being present means arbitrary remote COMMAND or actuator execution is available.

## 5. Fedora monitor setup

Use the current setup instructions and command-line options in the [HARS-LAB repository](https://github.com/rafalboruc/HARS-LAB). Older notes that refer to a particular checkout path or server invocation may no longer match the deployed tree.

Prefer a trusted Wi-Fi segment and an explicit firewall rule for the phone-to-Fedora connection. The fact that HomeDroid constrains paths and validates the configured host does not replace authentication or network isolation on the server.

## 6. Verification boundary

For HomeDroid changes affecting this integration, follow the branch-local verification instructions in [HARS AI architecture](homedroid-ai-hars-node.md): Node tests, Android unit tests, lint, APK build and production APK verification. Runtime acceptance against the deployed Fedora service and real NODEs is a separate step; Android tests and an APK build do not establish that the server or firmware is current.

Keep HomeDroid and HARS-LAB changes in their respective repositories and review them independently.
