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
