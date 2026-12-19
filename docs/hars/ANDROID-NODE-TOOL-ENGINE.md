# HomeDroid HARS Android Tool Engine
Status: **implementation plan — foundation only; remote NODE execution is not enabled**
Parent architecture: https://github.com/rafalboruc/HARS-LAB/blob/main/docs/architecture/HARS-UNIFIED-TOOL-LAYER.md

## 1. Purpose

HomeDroid will gain its own HARS NODE tool engine so the Android HARS AI agent can communicate with ESP32 NODEs directly over the local HARS network, without calling Fedora for every request.

This is an additional HARS capability, not a replacement for the existing HomeDroid MCP server or Fedora Gateway.

## 2. Separate catalogues

Keep three surfaces distinct:

1. **HomeDroid system tools** — the existing Android/HomeDroid MCP catalogue (services, network, files, modules, and phone-owned capabilities). Existing Android system-tools permission and write-approval boundaries remain authoritative.
2. **HARS NODE tools** — a dedicated catalogue for NODE identity, capabilities, status, readings, and approved diagnostics. It is bridged only to the HARS AI agent.
3. **Fedora Gateway tools** — Fedora-owned HARS operations and multi-NODE workflows. These remain available through the HARS agent's Gateway path, not by silently adding them to the ordinary Android system MCP catalogue.

The HARS AI agent may select Direct or Gateway routing, but route selection must not change tool identity, schema, permission requirements, or NODE-side safety rules.

## 3. Proposed module boundaries

Create a separate package/module conceptually named HarsNodeTools, aligned with existing project conventions:

- **NodeDiscovery** — discover candidate NODE endpoints and report discovery source/quality.
- **NodeRegistry** — logical NODE records, declared HWID, endpoint candidates, liveness, identity state, firmware/protocol versions, and capabilities.
- **NodeTransport** — transport-neutral interface for listing capabilities, opening/verifying a session, invoking a tool, and reporting errors.
- **DirectWifiTransport** — future adapter over existing HARS LINK Wi-Fi; no parallel ad-hoc control protocol.
- **GatewayTransport** — adapter to Fedora-owned HARS Gateway tools.
- **NodeToolCatalog** — canonical tool IDs, versions, schemas, operation class, permissions, and availability.
- **NodePermissionPolicy** — Android caller/agent approval plus operation policy. It cannot override NODE-local safety.
- **NodeToolExecutor** — validates requests, chooses approved route, correlates results, and normalizes errors.
- **HarsAiMcpBridge** — exposes the HARS NODE catalogue only to the HARS AI tool context.

These are logical boundaries, not a demand to create one class per bullet. Keep the first implementation small and consistent with project conventions.

## 4. Transport and discovery

The first Android change defines interfaces and a mock implementation only.

Future Direct Wi-Fi transport must:
- reuse existing HARS LINK envelope and semantics;
- use existing Wi-Fi/UDP transport (currently UDP 4211) only after the security contract is defined;
- avoid a second MCP server on ESP32;
- avoid a second competing NODE command protocol;
- report selected route explicitly as ANDROID_DIRECT or FEDORA_GATEWAY;
- distinguish endpoint observation from authenticated NODE identity;
- handle timeout, stale route, identity conflict, and unavailable capabilities.

Discovery should prefer supported local-network mechanisms such as Android NSD/mDNS where available. Explicitly handle Android local-network permission requirements for the target API/device. IP-range scanning must not be the only discovery mechanism. Permission denial should produce a clear unavailable state, not a silent fallback.

## 5. Proposed Android domain model

Names are illustrative and may follow current source conventions:

- **NodeId** — stable logical ID; never infer identity from IP alone.
- **NodeEndpoint** — address, transport, discovery source, last observed time.
- **NodeIdentityState** — DISCOVERED, OBSERVED, AUTHENTICATED, IDENTITY_CONFLICT, STALE, OFFLINE.
- **NodeCapability** — capability ID, hardware/profile constraints, implementation/version state.
- **NodeToolDefinition** — canonical tool ID/version, schemas, operation class, permission and safety metadata.
- **NodeToolRequest** — request/correlation ID, target, tool ID/version, validated arguments, route.
- **NodeToolResult** — typed status, structured result/error, timestamps, route and correlation ID.

A declared HWID is not authentication. A NODE is AUTHENTICATED only after the approved cryptographic protocol proves it.

## 6. First catalogue: observation only

Initial proposed tools:
- node.identity.get
- node.capabilities.list
- node.status.get
- node.readings.list
- node.diagnostics.catalog
- node.selftest.inputs.run — only after the firmware API is safely exposed through an authenticated adapter.

Output/self-test/actuator tools preserve BLOCKED/UNSUPPORTED semantics. Do not register an apparently executable actuator tool merely because a future name appears in documentation.

No configuration writes, GPIO operations, motor movement, or remote COMMAND path is part of the Android foundation.

## 7. Security boundaries

- Android MCP token authenticates a client to HomeDroid MCP; it does not authenticate an ESP32 NODE.
- Android user approval authorizes the Android agent to attempt an operation; it does not prove NODE identity or satisfy physical interlocks.
- Fedora Gateway authorization does not replace NODE-local checks.
- NODE validates authenticated caller/session, request integrity/freshness, operation permission, current state, and hardware interlocks locally.
- HARS LINK v1 currently lacks cryptographic peer authentication and message integrity. Direct remote execution remains disabled until a reviewed per-NODE authentication, anti-replay, provisioning, rotation, and revocation design exists.
- Record route, target, tool, decision, and result in audit logs. Never log tokens, private keys, or secret payload material.

## 8. Staged implementation

1. **Foundation:** package/domain contracts, registry, catalogue, route enum, result model, permission metadata, and mock transport. No network I/O to NODE.
2. **Conformance:** unit tests for schema validation, tool names/versioning, identity states, result mapping, route selection, and fail-closed behavior.
3. **Gateway adapter:** map existing Fedora tools to the canonical contract without changing ordinary HomeDroid MCP catalogue semantics.
4. **Security protocol:** align with HARS-LAB before implementing Direct Wi-Fi requests.
5. **Direct read-only:** discovery, authenticated session, identity/capability/status/readings, and transport fault tests.
6. **Diagnostics:** add individually approved diagnostic tools after firmware adapter and acceptance tests exist.

## 9. Initial acceptance criteria

The foundation is ready for review when:
- HARS NODE tools are isolated from Android system tools;
- a mock NODE can be registered and queried through the same executor used by future transports;
- Direct and Gateway route types share identical tool definitions and result semantics;
- observed and authenticated identity cannot be confused;
- denied, unknown, unsupported, stale, and blocked operations fail closed;
- tests prove no network/actuator side effects in the foundation phase.

A passing Android build and device validation are separate gates and must be recorded only after they are run on the ThinkPad and test device.


## 10. Three HARS tool domains exposed to the HARS AI agent

The HARS AI tool context will contain three explicitly separated namespaces under the shared ecosystem contract:

- `hars.android.*` — Android/HomeDroid-owned tools, executed on the phone.
- `hars.fedora.*` — Fedora host and HARS Gateway diagnostics, executed by Fedora through the Gateway/MCP route.
- `hars.node.*` — physical NODE-owned tools, executed and safety-checked by the target NODE or its approved adapter.

These domains must not be merged into the ordinary Android system MCP catalogue. HomeDroid remains the agent-facing client and policy boundary, but tool ownership and source of truth remain with the device that owns the capability. Route selection must be explicit and included in results/audit.

## 11. Fedora diagnostics catalogue

HomeDroid should consume the following Fedora-owned, initially read-only tools through the Fedora Gateway. It should not implement local shell execution or SSH as the primary mechanism for these diagnostics.

| Tool ID | Returned information |
|---|---|
| `hars.fedora.status.get` | Fedora host and Gateway summary |
| `hars.fedora.cpu.get` | CPU/load and bounded process summary |
| `hars.fedora.memory.get` | RAM and swap |
| `hars.fedora.thermal.get` | Available thermal sensors |
| `hars.fedora.storage.get` | Mounted filesystem capacity/usage |
| `hars.fedora.network.get` | Interfaces, addresses, routes and link state |
| `hars.fedora.services.list` | Allow-listed HARS-related service states |
| `hars.fedora.logs.get` | Bounded, filtered and redacted diagnostic excerpts |
| `hars.fedora.hars.get` | Gateway, MCP, HARS transport and collector health |
| `hars.fedora.nodes.list` | NODE registry, liveness, route and identity states |
| `hars.fedora.diagnostics.run` | Fixed read-only diagnostics suite |

The Fedora Gateway is the execution owner for these tools. Android must display the source as Fedora and preserve timestamp, freshness, source and status metadata. Unknown, stale, partial, permission-denied and unavailable values must remain explicit; never substitute phone measurements or inferred values.

Process summaries must be bounded and avoid leaking command-line secrets. Log retrieval must have strict time/line/byte limits, approved component filters and secret redaction. Do not expose unrestricted journal access or arbitrary file reads. NODE registry results must distinguish OBSERVED from AUTHENTICATED; Gateway connectivity is not proof of NODE authentication or physical health.

The initial catalogue is read-only. `hars.fedora.diagnostics.run` collects checks and never performs auto-fix/remediation. Restart, reconfiguration, updates, shutdown and other mutations are out of scope and require separately named privileged tools, explicit approval, audit and review.

## 12. Fedora adapter and test requirements

Extend the GatewayTransport/catalogue mapping to expose Fedora-owned definitions without moving their execution into Android. Preserve the existing Android MCP permission model and do not silently publish these tools as ordinary phone system tools.

Mock tests must cover:
- all canonical Fedora tool IDs and bounded input schemas;
- result source, timestamp, freshness and route metadata;
- stale, partial, unavailable, permission-denied and transport-error outcomes;
- process/log output bounds and secret redaction;
- NODE identity-state preservation (OBSERVED is not AUTHENTICATED);
- read-only diagnostics with no remediation/write side effects;
- separation between Android system tools, Fedora tools and NODE tools.

## 13. Revised staged implementation

1. **Foundation:** shared domain/result/catalogue contracts and mock transport; no NODE network I/O.
2. **Fedora diagnostics adapter:** map the read-only Fedora tool family through GatewayTransport and add the tests above.
3. **Conformance:** validate namespace ownership, schemas, identity states, routing and fail-closed behavior.
4. **Security protocol:** align with HARS-LAB before implementing Direct Wi-Fi NODE requests.
5. **Direct NODE read-only:** discovery and authenticated identity/capability/status/readings.
6. **Expanded diagnostics:** add individually approved NODE and host diagnostics after owner-side implementation and acceptance tests.
