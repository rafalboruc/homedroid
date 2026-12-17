# HomeDroid–HARS MCP acceptance runner

This workflow runs from GitHub Actions on the self-hosted `hars-imedia` runner
(label: `homedroid-mcp`) and connects to the phone's HomeDroid Streamable HTTP
MCP endpoint.

## Run

1. Open Actions → **HomeDroid HARS end-to-end acceptance**.
2. Select **Run workflow** on the merged/default branch.
3. Keep the known reachable MCP URL or enter the current HomeDroid endpoint.
4. Download the `homedroid-hars-acceptance-*` artifact after completion.

The repository secret `HOMEDROID_MCP_TOKEN` must be configured.

## Coverage

- MCP initialize, protocol negotiation, and tool discovery.
- HomeDroid status, services, modules, deployments, and network information.
- HARS gateway enabled state and live Fedora catalogue metadata.
- NODE inventory and live status for SORTOWNIK and ZASYP.
- CAN and Wi-Fi link state plus status freshness.
- Fedora diagnostic catalogue metadata and actuation guard, when supplied.

The runner does not guess reading names: the MCP schema currently exposes
`get_node_reading.reading` as a free-form string rather than an enum. It records
that limitation instead of generating speculative calls. If the API later
publishes an allowlist enum, the runner will test each advertised reading.

## Safety

Read-only calls only. It never invokes `run_diagnostic`,
`run_diagnostic_sequence`, PING/ACK, actuator/GPIO operations, service
restarts, deployments, file writes, or configuration changes.

Reports are generated as JSON and Markdown and uploaded as a 30-day Actions
artifact. A failed required check fails the job.
