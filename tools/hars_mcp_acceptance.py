#!/usr/bin/env python3
"""Read-only end-to-end acceptance test for HomeDroid MCP -> Fedora HARS -> NODEs."""
from __future__ import annotations

import ipaddress
import json
import os
import sys
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit, urlunsplit


OUT = Path(os.environ.get("REPORT_DIR", "hars-acceptance-report"))


class MCPFailure(RuntimeError):
    pass


class NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Never forward an authenticated MCP request to a redirect target."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def validate_mcp_url(raw_url: str, allowed_hosts: str) -> str:
    """Return a safe canonical endpoint or reject it before sending credentials."""
    if not raw_url or raw_url != raw_url.strip() or any(ch.isspace() for ch in raw_url):
        raise MCPFailure("MCP_URL is empty or contains whitespace")
    if "?" in raw_url or "#" in raw_url:
        raise MCPFailure("MCP_URL must not contain a query string or fragment")

    try:
        parsed = urlsplit(raw_url)
        host = parsed.hostname
        port = parsed.port
    except ValueError as exc:
        raise MCPFailure(f"MCP_URL is malformed: {exc}") from exc

    if parsed.scheme not in ("https", "http"):
        raise MCPFailure("MCP_URL must use HTTPS or explicitly allowed private HTTP")
    if not host or parsed.username is not None or parsed.password is not None:
        raise MCPFailure("MCP_URL must contain a host and must not contain user information")
    if parsed.path != "/mcp":
        raise MCPFailure("MCP_URL path must be exactly /mcp")
    if port is not None and not 1 <= port <= 65535:
        raise MCPFailure("MCP_URL port is outside the valid range")

    allowed = {
        item.strip().lower().rstrip(".").strip("[]")
        for item in allowed_hosts.split(",")
        if item.strip()
    }
    normalized_host = host.lower().rstrip(".")
    if not allowed or normalized_host not in allowed:
        raise MCPFailure("MCP_URL host is not present in MCP_ALLOWED_HOSTS")

    if parsed.scheme == "http":
        try:
            address = ipaddress.ip_address(normalized_host)
        except ValueError as exc:
            raise MCPFailure("Plain HTTP is allowed only for an explicitly allowed private IP address") from exc
        if not address.is_private or any((
            address.is_global, address.is_loopback, address.is_link_local,
            address.is_multicast, address.is_reserved, address.is_unspecified,
        )):
            raise MCPFailure("Plain HTTP is allowed only for a private, non-special IP address")

    # User information, query strings and fragments are rejected above. Keep only
    # the validated scheme/authority and the fixed MCP endpoint in reports.
    return urlunsplit((parsed.scheme, parsed.netloc, "/mcp", "", ""))


def redact(value: object, token: str) -> str:
    rendered = str(value)
    return rendered.replace(token, "[REDACTED]") if token else rendered


def redact_value(value, token: str):
    """Redact secrets recursively before response data is written to a report."""
    if isinstance(value, str):
        return redact(value, token)
    if isinstance(value, list):
        return [redact_value(item, token) for item in value]
    if isinstance(value, dict):
        return {
            redact(key, token) if isinstance(key, str) else key: redact_value(item, token)
            for key, item in value.items()
        }
    return value


class MCPClient:
    def __init__(self, endpoint: str, token: str):
        self.endpoint = endpoint
        self.token = token
        self.session_id = None
        self.request_id = 0
        self.opener = urllib.request.build_opener(NoRedirectHandler())

    def request(self, method, params=None, notification=False):
        self.request_id += 1
        payload = {"jsonrpc": "2.0", "method": method}
        if not notification:
            payload["id"] = self.request_id
        if params is not None:
            payload["params"] = params
        headers = {
            "Authorization": f"Bearer {self.token}",
            "Content-Type": "application/json",
            "Accept": "application/json, text/event-stream",
        }
        if self.session_id:
            headers["Mcp-Session-Id"] = self.session_id
        req = urllib.request.Request(
            self.endpoint,
            data=json.dumps(payload).encode(),
            headers=headers,
            method="POST",
        )
        try:
            with self.opener.open(req, timeout=30) as response:
                self.session_id = response.headers.get("Mcp-Session-Id") or self.session_id
                raw = response.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as exc:
            with exc:
                code = exc.code
                body = exc.read().decode("utf-8", "replace")[:500]
            raise MCPFailure(
                f"{method}: HTTP {code}: {redact(body, self.token)}"
            ) from exc
        except Exception as exc:
            raise MCPFailure(f"{method}: {redact(exc, self.token)}") from exc
        if notification or not raw.strip():
            return None
        try:
            return json.loads(raw)
        except json.JSONDecodeError:
            for line in reversed([x[6:] for x in raw.splitlines() if x.startswith("data: ")]):
                try:
                    return json.loads(line)
                except json.JSONDecodeError:
                    pass
        raise MCPFailure(f"{method}: invalid JSON/SSE response")

    def call(self, name, arguments=None):
        response = self.request("tools/call", {"name": name, "arguments": arguments or {}})
        if not isinstance(response, dict):
            raise MCPFailure(f"{name}: empty response")
        if response.get("error"):
            raise MCPFailure(f"{name}: {response['error']}")
        result = response.get("result")
        if not isinstance(result, dict):
            raise MCPFailure(f"{name}: missing result")
        if result.get("isError") is True:
            raise MCPFailure(f"{name}: {result.get('content')}")
        texts = [
            x.get("text", "")
            for x in result.get("content", [])
            if isinstance(x, dict) and x.get("type") == "text"
        ]
        if len(texts) == 1:
            try:
                return json.loads(texts[0])
            except json.JSONDecodeError:
                return texts[0]
        return {"content": result.get("content", [])}


checks = []
data = {}


def record(name, ok, detail, value=None, token=""):
    safe_detail = redact(detail, token)
    checks.append({"name": name, "ok": bool(ok), "detail": safe_detail})
    print(f"[{'PASS' if ok else 'FAIL'}] {name}: {safe_detail}", flush=True)
    if value is not None:
        data[name] = redact_value(value, token)


def main():
    started = datetime.now(timezone.utc)
    token = os.environ.get("MCP_TOKEN", "")
    endpoint = "<rejected>"
    checks.clear()
    data.clear()
    try:
        if not token:
            raise MCPFailure("MCP_TOKEN is missing")
        if token != token.strip():
            raise MCPFailure("MCP_TOKEN contains leading or trailing whitespace")
        endpoint = validate_mcp_url(
            os.environ.get("MCP_URL", ""),
            os.environ.get("MCP_ALLOWED_HOSTS", ""),
        )
        client = MCPClient(endpoint, token)
        tools = {}
        init = client.request("initialize", {
            "protocolVersion": "2025-03-26",
            "capabilities": {},
            "clientInfo": {"name": "homedroid-hars-acceptance-runner", "version": "2.1"},
        })
        protocol = ((init or {}).get("result") or {}).get("protocolVersion")
        record("mcp_initialize", protocol == "2025-03-26",
               f"protocolVersion={protocol}", init, token)
        client.request("notifications/initialized", notification=True)
        listed = client.request("tools/list", {})
        raw = ((listed or {}).get("result") or {}).get("tools")
        if not isinstance(raw, list):
            raise MCPFailure("tools/list missing result.tools[]")
        tools = {x["name"]: x for x in raw if isinstance(x, dict) and x.get("name")}
        required = {
            "get_status", "list_services", "list_modules", "list_deployments",
            "network_info", "hars_gateway_status", "list_nodes", "get_node_status",
            "get_node_reading", "get_diagnostic_catalog",
        }
        missing = sorted(required - set(tools))
        record("tool_discovery", not missing,
               f"{len(tools)} tools discovered; missing={missing}",
               [{"name": n, "inputSchema": t.get("inputSchema", {})}
                for n, t in tools.items()], token)

        for name in ("get_status", "list_services", "list_modules", "list_deployments", "network_info"):
            if name not in tools:
                record("homedroid_" + name, False, "tool missing", token=token)
                continue
            try:
                value = client.call(name)
                record("homedroid_" + name, isinstance(value, (dict, list, str)),
                       "read-only call returned data", value, token)
            except Exception as exc:
                record("homedroid_" + name, False, exc, token=token)

        try:
            gateway = client.call("hars_gateway_status")
            ok = (
                isinstance(gateway, dict) and gateway.get("enabled") is True
                and gateway.get("hostConfigured") is True
                and gateway.get("catalogSource") == "FEDORA"
                and isinstance(gateway.get("catalogTools"), int)
                and gateway.get("catalogTools", 0) > 0
                and gateway.get("lastError") in (None, "")
            )
            record("hars_gateway", ok, json.dumps(gateway, ensure_ascii=False), gateway, token)
        except Exception as exc:
            record("hars_gateway", False, exc, token=token)

        try:
            inventory = client.call("list_nodes")
            names = {
                n.get("name") for n in inventory.get("nodes", [])
            } if isinstance(inventory, dict) else set()
            record("hars_node_inventory", {"SORTOWNIK", "ZASYP"}.issubset(names),
                   f"nodes={sorted(str(x) for x in names)}", inventory, token)
        except Exception as exc:
            record("hars_node_inventory", False, exc, token=token)

        # One direct status observation per NODE. This runner does not exercise
        # the per-task NodeObservationGuard used by the HARS AI agent.
        for node in ("SORTOWNIK", "ZASYP"):
            try:
                status = client.call("get_node_status", {"node": node})
                obj = status.get("node", {}) if isinstance(status, dict) else {}
                can = obj.get("can", {})
                wifi = obj.get("wifi", {})
                age = obj.get("age_seconds")
                ok = (
                    status.get("ok") is True and status.get("source") == "LIVE"
                    and obj.get("name") == node and obj.get("status") == "ONLINE"
                    and can.get("status") == "ONLINE" and wifi.get("status") == "ONLINE"
                    and isinstance(age, (int, float)) and age < 15
                )
                detail = (
                    f"source={status.get('source')}, status={obj.get('status')}, "
                    f"CAN={can.get('status')}, Wi-Fi={wifi.get('status')}, age={age}s, "
                    f"IP={wifi.get('source_ip')}"
                )
                record("node_" + node.lower() + "_live_status", ok, detail, status, token)
            except Exception as exc:
                record("node_" + node.lower() + "_live_status", False, exc, token=token)

        try:
            catalog = client.call("get_diagnostic_catalog")
            ok = isinstance(catalog, (dict, list)) and bool(catalog)
            record("diagnostic_catalog", ok,
                   "catalogue retrieved; diagnostic commands not executed", catalog, token)
            if isinstance(catalog, dict) and "actuation_enabled" in catalog:
                record("actuation_guard", catalog.get("actuation_enabled") is False,
                       f"actuation_enabled={catalog.get('actuation_enabled')}", token=token)
        except Exception as exc:
            record("diagnostic_catalog", False, exc, token=token)

        reading_schema = (
            tools.get("get_node_reading", {}).get("inputSchema", {})
            .get("properties", {}).get("reading", {})
        )
        enum = reading_schema.get("enum") if isinstance(reading_schema, dict) else None
        record(
            "reading_schema_discovery",
            "get_node_reading" in tools,
            "schema inspected only; no get_node_reading calls are made by this runner"
            + (f"; advertised enum values={len(enum)}" if isinstance(enum, list) else
               "; reading is free-form or has no enum"),
            token=token,
        )

    except Exception as exc:
        record("runner_fatal", False, exc, token=token)
    finally:
        finished = datetime.now(timezone.utc)
        summary = {
            "passed": sum(x["ok"] for x in checks),
            "failed": sum(not x["ok"] for x in checks),
            "total": len(checks),
        }
        report = {
            "started_at": started.isoformat(),
            "finished_at": finished.isoformat(),
            "duration_seconds": round((finished - started).total_seconds(), 3),
            "mcp_endpoint": endpoint,
            "checks": checks,
            "data": data,
            "summary": summary,
        }
        OUT.mkdir(parents=True, exist_ok=True)
        (OUT / "hars-acceptance.json").write_text(
            json.dumps(report, indent=2, ensure_ascii=False) + "\n"
        )
        lines = [
            "# HomeDroid-HARS MCP acceptance report", "",
            f"- Started: {report['started_at']}",
            f"- Duration: {report['duration_seconds']} s",
            f"- MCP endpoint: {endpoint}", "",
            f"## Summary: {summary['passed']} passed / {summary['failed']} failed / {summary['total']} total",
            "", "| Check | Result | Detail |", "|---|---:|---|",
        ]
        for check in checks:
            detail = check["detail"].replace("|", "/").replace("\n", " ")
            lines.append(
                f"| {check['name']} | {'PASS' if check['ok'] else 'FAIL'} | {detail} |"
            )
        lines += [
            "", "## Safety", "",
            "Read-only MCP tools only (the MCP JSON-RPC transport uses HTTP POST). "
            "The runner performs one get_node_status call per NODE and does not call "
            "get_node_reading, run_diagnostic, run_diagnostic_sequence, PING/ACK, "
            "actuator/GPIO, restart, deployment, file-write, or configuration operations.",
            "This integration runner does not test the HARS AI per-task NodeObservationGuard; "
            "that rule is covered by the Android unit tests.", "",
            "Authenticated requests do not follow HTTP redirects. The endpoint must use HTTPS "
            "or explicitly allowlisted private-IP HTTP. The report stores only the validated "
            "endpoint and never stores the MCP bearer token.", "",
        ]
        (OUT / "hars-acceptance.md").write_text("\n".join(lines))
        print(f"REPORT_DIR={OUT}")
        print(f"SUMMARY={summary}")
    return 0 if checks and all(x["ok"] for x in checks) else 1


if __name__ == "__main__":
    sys.exit(main())
