# HomeDroid–HARS MCP acceptance runner

This workflow runs from GitHub Actions on the self-hosted `hars-imedia` runner
(label: `homedroid-mcp`) and connects to the phone's HomeDroid Streamable HTTP
MCP endpoint.

## Configuration

Configure both of these repository settings before running the workflow:

- Secret `HOMEDROID_MCP_TOKEN`: the HomeDroid MCP bearer token.
- Repository variable `MCP_ALLOWED_HOSTS`: a comma-separated allowlist of
  exact hostnames or IP addresses, without schemes, paths, or ports. Include
  only the current HomeDroid endpoint hosts that the self-hosted runner should
  be allowed to contact. For example, a private-LAN deployment may list its
  current phone IP; a Tailscale deployment may list its exact `.ts.net`
  hostname.

The manually supplied `MCP_URL` must use the exact `/mcp` path and a host in
`MCP_ALLOWED_HOSTS`. HTTPS is supported for allowlisted hosts. Plain HTTP is
accepted only for an allowlisted literal private IP address; HTTP hostnames,
public IP addresses, loopback, link-local, multicast, reserved, and unspecified
addresses are rejected. Do not add broad or third-party hosts to the allowlist.

The runner rejects URL user information, query strings, and fragments. It does
not follow HTTP redirects, so an authenticated request cannot be redirected
to another host. Reports contain only the validated endpoint, never the bearer
token.

## Run

1. Open Actions → **HomeDroid HARS end-to-end acceptance**.
2. Select **Run workflow** on the merged/default branch.
3. Enter the current MCP endpoint URL reachable from `hars-imedia`.
4. Download the `homedroid-hars-acceptance-*` artifact after completion.

## Coverage

- MCP initialize, protocol negotiation, and tool discovery.
- HomeDroid status, services, modules, deployments, and network information.
- HARS gateway enabled state and live Fedora catalogue metadata.
- NODE inventory and one live status observation for each of SORTOWNIK and ZASYP.
- CAN and Wi-Fi link state plus status freshness.
- Fedora diagnostic catalogue metadata and actuation guard, when supplied.
- URL allowlist validation, private-HTTP restrictions, token redaction, and
  redirect blocking through standard-library unit tests.

The runner inspects the `get_node_reading` schema but never calls
`get_node_reading`. It does not guess reading names or execute every advertised
enum value.

## Safety and scope

The MCP JSON-RPC transport uses HTTP POST, but the runner invokes read-only
MCP tools only. It never invokes `run_diagnostic`,
`run_diagnostic_sequence`, PING/ACK, actuator/GPIO operations, service
restarts, deployments, file writes, or configuration changes.

This is an integration acceptance runner, not a test of the HARS AI agent's
per-task `NodeObservationGuard`. It performs one direct
`get_node_status` call per NODE; it does not exercise the agent's
single-observation policy. That policy is covered by Android unit tests.

Reports are generated as JSON and Markdown and uploaded as a 30-day Actions
artifact. A failed required check fails the job.
