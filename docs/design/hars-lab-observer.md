# HomeDroid HARS-LAB observer

## Implemented first integration slice

The HomeDroid MCP/AI agent exposes two read-only tools:

- `hars_lab_health(host, port=8080)` — GET `/api/health`;
- `hars_lab_status(host, port=8080)` — GET `/api/status`;
- `hars_lab_events(host, port=8080)` — GET `/api/events`;
- `hars_lab_protocol_status(host, port=8080)` — GET `/api/protocol/status`;
- `hars_lab_protocol_events(host, port=8080)` — GET `/api/protocol/events`;
- `hars_lab_transport_comparison(host, port=8080)` — GET `/api/transport-comparison`.

The dedicated HARS AI dashboard page configures the Fedora private IPv4 target and chooses a
read-only profile. Its internal agent reuses the existing HomeDroid AI model selection, MCP
tool registry and MCP audit log; it does not create another MCP server. The configured host and
port are injected by HomeDroid, not chosen by the model.

The host must be an explicitly supplied private IPv4 address (RFC1918 or Tailscale CGNAT range). The client accepts only the two fixed paths, does not follow redirects, uses short timeouts, and caps response size. Calls pass through the existing MCP audit path. No new dependency or Android permission is required.

The monitor's existing `source` / `source_mode` field is authoritative for interpreting observations:

- `MOCK`: demonstration data; never describe it as real NODE traffic.
- `LIVE`: the Fedora monitor is observing live host traffic. Inspect the individual CAN/Wi-Fi state before claiming a transport is active.
- `LIVE_UNAVAILABLE`: live capture is not available.

## Fedora monitor setup

The HARS-LAB monitor currently binds to loopback by default. To make it reachable from the phone, it must be deliberately bound to a trusted interface, for example:

```bash
cd HARS-LAB/lab/web
python3 server.py --host 0.0.0.0 --source socketcan --interface can0
```

For passive UDP observation, add `--wifi-port 4210` and, only when known, `--sortownik-ip` / `--zasyp-ip`. This remains passive: it does not transmit HARS packets. The monitor has no authentication today. Do not expose it to an untrusted LAN or the public Internet; use a trusted network boundary / firewall. The HomeDroid client refuses public IP targets but that is not a substitute for securing the Fedora service.

## Deliberate limitations

This is an observer integration, not yet a test runner:

- it does not create a `runId`, start/cancel a test, or fabricate events;
- it does not send UDP HELLO, Identity Card requests, HLNK PING, COMMAND or any other packet;
- it does not control NODE outputs;
- it does not claim that a NODE is reachable from a monitor's host counters alone.

The current NODE LINK implementation uses UDP port 4210 for discovery and operational envelopes, and requires a valid peer identity/route before operational unicast. The documented LINK v1 command path is fail-closed: remote COMMAND is rejected because the trust verifier is unset and no safe executor is registered. An Android phone also cannot truthfully invent an eFuse-derived 48-bit NODE hardware identity for the HLNK source field. Therefore direct Android-to-NODE PING/COMMAND is not enabled by this slice.

The next safe step is to add an authenticated run-control/event-correlation API to HARS-LAB and a Fedora-side HARS adapter that owns a real host identity, uses the current protocol implementation, and publishes observed TX/RX/PONG results. HomeDroid can then orchestrate that adapter without impersonating a NODE or bypassing firmware authorization.
