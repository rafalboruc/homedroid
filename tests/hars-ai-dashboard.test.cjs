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

test('HARS AI uses the authenticated Fedora-owned tool catalogue and shares the AI agent loop', () => {
  assert.match(ai, /getSharedPreferences\("hars_ai"/);
  assert.ok(ai.includes("hars-ai-audit.jsonl"));
  assert.match(ai, /McpCore\.agent\(/);
  assert.match(ai, /McpCore\.openAiTools\(tools\)/);
  assert.match(ai, /Fedora owns the HARS tool catalog/);
  assert.match(ai, /fetchFedoraTools\(/);
  assert.match(ai, /callFedoraTool\(/);
  assert.match(ai, /toolCatalogSource\", \"FEDORA/);
  assert.match(ai, /requestMethod = "GET"/);
  assert.match(ai, /requestMethod = "POST"/);
  assert.match(ai, /heartbeatEndpoint/);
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
  assert.match(lab, /ANDROID_AI_TOOL_CATALOG_PATH/);
  assert.match(lab, /ANDROID_AI_TOOL_CALL_PATH/);
  assert.match(lab, /fun androidAiToolSignature\(/);
  assert.match(lab, /fun parseToolCatalog\(/);
});

test('HARS-LAB endpoints are allowlisted and HomeDroid MCP stays HARS-free', () => {
  assert.match(lab, /fun isReadOnlyPath\(path: String\): Boolean =[\s\S]*NODES_PATH/);
  const readOnlyPolicy = lab.slice(lab.indexOf("fun isReadOnlyPath"), lab.indexOf("fun diagnosticEndpoint"));
  assert.doesNotMatch(readOnlyPolicy, /ANDROID_AI_TOOL_(CATALOG|CALL)_PATH/);
  assert.match(lab, /fun toolEndpoint\(/);
  assert.doesNotMatch(mcp, /Tool\("hars_/);
  assert.doesNotMatch(server, /"hars_lab_(status|events)"/);
  assert.match(mcp, /fun agent\(/);
});

test('HARS AI partial settings updates preserve the saved Fedora host and port', () => {
  const save = ai.slice(ai.indexOf('private fun saveSettings(body: JSONObject)'), ai.indexOf('private fun observe(path: String)'));
  assert.match(save, /if \(body\.has\("host"\)\) body\.optString\("host"\)\.trim\(\)\s*else prefs\.getString\("host", ""\)\.orEmpty\(\)/);
  assert.match(save, /if \(body\.has\("port"\)\) body\.optInt\("port", HarsLabCore\.DEFAULT_PORT\)\s*else prefs\.getInt\("port", HarsLabCore\.DEFAULT_PORT\)/);
  assert.match(save, /if \(body\.has\("host"\)\) editor\.putString\("host", host\)/);
  assert.match(save, /if \(body\.has\("port"\)\) editor\.putInt\("port", port\)/);
  assert.match(save, /check\(editor\.commit\(\)\)/);
  assert.doesNotMatch(save, /prefs\.edit\(\)\.putString\("host", host\)/);
});



test('queued HARS AI tasks hide diagnostics and re-check Allow changes before forwarding', () => {
  const worker = ai.slice(ai.indexOf('private fun pollAndroidAiTask()'), ai.indexOf('private fun postTaskJson('));
  assert.ok(lab.includes('fun taskTools(tools: List<McpCore.Tool>, allowWrite: Boolean)'));
  assert.ok(lab.includes('fun requireTaskToolPermission(tool: McpCore.Tool, allowWrite: Boolean)'));
  assert.ok(worker.includes('HarsLabCore.taskTools('));
  assert.ok(worker.includes('Diagnostics are disabled because MCP Allow changes is off'));
  assert.ok(worker.includes('HarsLabCore.requireTaskToolPermission(tool, mcp.agentWriteAllowed())'));
  assert.ok(worker.includes('val diagnosticRequested = allowDiagnosticTools &&'));
});

test('HARS AI configuration and agent are local to this phone, not cluster peers', () => {
  assert.match(dashboard, /harsAi\.handle\(r, seg\.drop\(1\), fromPeer = peer != null\)/);
  assert.match(ai, /if \(fromPeer\) return Response\.error\(403/);
});
