# HARS AI integration

## Purpose

HARS AI is a dedicated HomeDroid dashboard area for an AI agent that can observe and explain
the HARS ecosystem: the Android host, HARS-LAB on Fedora, the HARS protocol/testbench and
physical HARS NODE devices. It is intentionally separate from the general HomeDroid AI page
(model/runtime configuration) and the general HomeDroid MCP server (tools exposed by the phone
to external clients).

## Boundaries

- HomeDroid AI owns model providers, local llama.cpp runtime and general chat.
- HomeDroid MCP remains the server that exposes approved HomeDroid phone tools to external MCP
  clients.
- HARS AI owns HARS-specific context, policy, Fedora bridge connection, HARS MCP client,
  diagnostics and eventual audited operations.
- Fedora/HARS-LAB remains the authoritative source for server and testbench observations.
- NODEs remain independent devices. Wi-Fi reachability does not imply trust or command authority.
- NODE command execution is out of scope until identity, pairing/trust, authorization, approval,
  replay protection and audit requirements are defined.

## Initial operating profiles

| Profile | Initial intent | Available now |
|---|---|---:|
| READ ONLY | Observe and explain verified state | Configuration only |
| SAFE MODE | Restrained read-only activity and polling | Configuration only |
| DIAGNOSTICS | Read-only protocol and service diagnostics | Configuration only |
| CONTROLLED | Explicitly approved operations | Locked |
| AUTONOMOUS | Bounded autonomous operation | Locked |

The first implementation stores READ ONLY as the default. The API accepts only READ ONLY,
SAFE MODE and DIAGNOSTICS. The latter two do not yet enable remote tools; they are policy
profiles reserved for the bridge/tool implementation.

## Connection configuration

HARS AI has two separate outbound integration slots:

1. **HARS Bridge** — the future authenticated read-only API on Fedora for HARS-LAB status,
   testbench observations, protocol events and NODE inventory/telemetry.
2. **HARS MCP Client** — the future MCP client connection to HARS-specific tools. This is
   independent of the existing HomeDroid MCP server.

Connection URLs and bearer tokens are stored independently. Tokens use HomeDroid's encrypted
SecretStore and are never returned by the dashboard API. Saving an endpoint does not make a
network request and the UI explicitly reports it as untested.

## Current implementation boundary

Implemented in this slice:

- dedicated #hars-ai dashboard page and direct /hars-ai link;
- separate /api/hars-ai settings API;
- default READ ONLY profile;
- SAFE MODE and DIAGNOSTICS profile selection;
- independent HARS Bridge and HARS MCP endpoint/token settings;
- URL validation and encrypted token storage;
- explicit UI states for not configured / configured but not tested;
- no write or autonomous access.

Not implemented yet:

- Fedora HARS Bridge server/API;
- HARS MCP client transport, initialization, tool discovery and invocation;
- verified HARS-LAB and NODE data ingestion;
- context/topology model with timestamps and source provenance;
- diagnostic tools;
- approval workflow and command executor.

No endpoint, tool, NODE state or successful connection is fabricated by the initial UI.

## Next implementation stages

1. Audit the actual Fedora HARS-LAB and protocol/testbench APIs and define a versioned read-only
   bridge contract.
2. Implement and test the Fedora bridge with explicit source timestamps and stale/offline states.
3. Implement an outbound MCP client in HomeDroid HARS AI, separate from the inbound HomeDroid
   MCP server.
4. Add a normalized HARS context model: domains, server identity, NODE identity/type, observed
   links, telemetry, events, timestamps and provenance.
5. Expose read-only tools to the model and prove it can answer questions from live data.
6. Add diagnostics, then separately design approved control operations. Never infer write
   authority from device discovery or network reachability.
