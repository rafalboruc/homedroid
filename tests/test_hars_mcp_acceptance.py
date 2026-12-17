"""Unit tests for the read-only HomeDroid HARS MCP acceptance runner."""
from __future__ import annotations

import atexit
import importlib.util
import os
import shutil
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


_TEST_OUT = tempfile.mkdtemp(prefix="hars-mcp-acceptance-test-")
atexit.register(shutil.rmtree, _TEST_OUT, ignore_errors=True)
os.environ.setdefault("REPORT_DIR", _TEST_OUT)
os.environ.setdefault("MCP_URL", "https://mcp.example.ts.net/mcp")
os.environ.setdefault("MCP_TOKEN", "unit-test-token")
os.environ.setdefault("MCP_ALLOWED_HOSTS", "mcp.example.ts.net")

_ROOT = Path(__file__).resolve().parents[1]
_SPEC = importlib.util.spec_from_file_location(
    "hars_mcp_acceptance", _ROOT / "tools" / "hars_mcp_acceptance.py"
)
assert _SPEC and _SPEC.loader
runner = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(runner)


class EndpointValidationTests(unittest.TestCase):
    def test_allows_allowlisted_https_host(self):
        self.assertEqual(
            runner.validate_mcp_url(
                "https://mcp.example.ts.net/mcp", "mcp.example.ts.net"
            ),
            "https://mcp.example.ts.net/mcp",
        )

    def test_allows_allowlisted_private_ip_over_http(self):
        self.assertEqual(
            runner.validate_mcp_url(
                "http://10.149.172.73:8800/mcp", "10.149.172.73"
            ),
            "http://10.149.172.73:8800/mcp",
        )

    def test_rejects_unallowlisted_https_host(self):
        with self.assertRaises(runner.MCPFailure):
            runner.validate_mcp_url(
                "https://attacker.example/mcp", "mcp.example.ts.net"
            )

    def test_rejects_http_hostname_even_if_allowlisted(self):
        with self.assertRaises(runner.MCPFailure):
            runner.validate_mcp_url("http://mcp.example.ts.net/mcp", "mcp.example.ts.net")

    def test_rejects_public_ip_over_http(self):
        with self.assertRaises(runner.MCPFailure):
            runner.validate_mcp_url("http://8.8.8.8/mcp", "8.8.8.8")

    def test_rejects_userinfo_query_and_fragment(self):
        invalid_urls = (
            "https://user:pass@mcp.example.ts.net/mcp",
            "https://mcp.example.ts.net/mcp?token=secret",
            "https://mcp.example.ts.net/mcp#fragment",
        )
        for url in invalid_urls:
            with self.subTest(url=url), self.assertRaises(runner.MCPFailure):
                runner.validate_mcp_url(url, "mcp.example.ts.net")

    def test_rejects_non_mcp_path_and_non_http_scheme(self):
        for url in (
            "https://mcp.example.ts.net/other",
            "ftp://mcp.example.ts.net/mcp",
        ):
            with self.subTest(url=url), self.assertRaises(runner.MCPFailure):
                runner.validate_mcp_url(url, "mcp.example.ts.net")


class RedirectProtectionTests(unittest.TestCase):
    def test_authenticated_request_does_not_follow_redirect(self):
        seen = []

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                seen.append((self.path, self.headers.get("Authorization")))
                self.send_response(302)
                self.send_header("Location", "/redirect-target")
                self.end_headers()

            def log_message(self, *_args):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            endpoint = f"http://127.0.0.1:{server.server_port}/mcp"
            client = runner.MCPClient(endpoint, "unit-test-token")
            with self.assertRaises(runner.MCPFailure):
                client.request("initialize", {})
            self.assertEqual(len(seen), 1)
            self.assertEqual(seen[0][0], "/mcp")
            self.assertEqual(seen[0][1], "Bearer unit-test-token")
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=2)

    def test_redaction_removes_bearer_token(self):
        self.assertEqual(
            runner.redact("request failed: unit-test-token", "unit-test-token"),
            "request failed: [REDACTED]",
        )

    def test_report_values_are_recursively_redacted(self):
        source = {
            "message": "echo unit-test-token",
            "nested": [{"authorization": "Bearer unit-test-token"}],
        }
        self.assertEqual(
            runner.redact_value(source, "unit-test-token"),
            {
                "message": "echo [REDACTED]",
                "nested": [{"authorization": "Bearer [REDACTED]"}],
            },
        )


if __name__ == "__main__":
    unittest.main()
