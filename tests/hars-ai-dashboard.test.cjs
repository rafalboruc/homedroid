'use strict';
// HARS AI must remain a separate dashboard surface while reusing only the shared model/agent loop.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');

const read = path => fs.readFileSync(path, 'utf8').replace(/\\r\\n/g, '\\n');
const html = read('app/src/main/assets/dashboard.html');
const ai = read('app/src/main/java/dev/homedroid/HarsAi.kt');
const lab = read('app/src/main/java/dev/homedroid/HarsLabCore.kt');
const mcp = read('app/src/main/java/dev/homedroid/McpCore.kt');
const server = read('app/src/main/java/dev/homedroid/Mcp.kt');
const dashboard = read('app/src/main/java/dev/homedroid/Dashboard.kt');

test('HARS AI has its own visible dashboard tab and page', () => {
  assert.match(html, /<a title="HARS AI" href="#hars-ai" data-tab="hars-ai">/);
  assert.match(html, /<section data-view="hars-ai" class="hidden">/);
  assert.match(html, /registerPage\('hars-ai', renderHarsAi, 0\)/);
  for (const id of ['harsAiHost', 'harsAiPort', 'harsAiModel', 'harsAiForm', 'harsAiAudit',
    'harsAiProtocolStatus', 'harsAiProtocolEvents']) assert.ok(html.includes(`id="${id}"`), id);
  for (const action of ['harsAiSave', 'harsAiStatus', 'harsAiEvents', 'harsAiProtocolStatus', 'harsAiProtocolEvents', 'harsAiAudit']) {
    assert.ok(html.includes(`data-act="${action}"`), action);
  }
});

test('HARS AI owns its config, audit and read-only tool catalogue but shares the AI agent loop', () => {
  assert.match(ai, /getSharedPreferences\("hars_ai"/);
  assert.ok(ai.includes("hars-ai-audit.jsonl"));
  assert.match(ai, /McpCore\.agent\(/);
  assert.match(ai, /McpCore\.openAiTools\(tools\)/);
  assert.match(ai, /HARS AI currently exposes read-only tools only/);
  assert.match(ai, /requestMethod = "GET"/);
  assert.match(ai, /requestMethod = "POST"/);
  assert.match(ai, /ANDROID_AI_HEARTBEAT_PATH/);
  assert.match(ai, /android_ai_token/);
  assert.match(ai, /androidAiSignature/);
  assert.match(ai, /heartbeatConfigured/);
  assert.match(html, /id="harsAiToken"/);
  assert.match(html, /data-act="harsAiClearToken"/);
  assert.match(dashboard, /harsAi\.start\(\)/);
  assert.match(dashboard, /harsAi\.stop\(\)/);
  assert.match(lab, /PROTOCOL_STATUS_PATH = "\/api\/protocol\/status"/);
  assert.match(lab, /PROTOCOL_EVENTS_PATH = "\/api\/protocol\/events"/);
  assert.match(lab, /fun heartbeatEndpoint\(/);
  assert.match(lab, /fun androidAiSignature\(/);
});

test('HARS-LAB endpoints are allowlisted and HomeDroid MCP stays HARS-free', () => {
  assert.match(lab, /fun isReadOnlyPath\(path: String\): Boolean = path in setOf\(STATUS_PATH, EVENTS_PATH, PROTOCOL_STATUS_PATH, PROTOCOL_EVENTS_PATH\)/);
  assert.doesNotMatch(mcp, /Tool\("hars_/);
  assert.doesNotMatch(server, /"hars_lab_(status|events)"/);
  assert.match(mcp, /fun agent\(/);
});

test('HARS AI configuration and agent are local to this phone, not cluster peers', () => {
  assert.match(dashboard, /harsAi\.handle\(r, seg\.drop\(1\), fromPeer = peer != null\)/);
  assert.match(ai, /if \(fromPeer\) return Response\.error\(403/);
});
