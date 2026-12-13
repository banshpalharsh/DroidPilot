import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import type { AddressInfo } from 'node:net';
import WebSocket from 'ws';
import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { StreamableHTTPClientTransport } from '@modelcontextprotocol/sdk/client/streamableHttp.js';
import { loadConfig } from '../src/config.js';
import { createRelay, type Relay } from '../src/server.js';
import { TOOLS } from '../src/tools.js';

const SECRET = crypto.randomBytes(32).toString('hex');
const SETUP_KEY = 'test-setup-key-123456';
const REDIRECT = 'https://claude.ai/api/mcp/auth_callback';
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'dp-relay-'));
let relay: Relay;
let base = '';
let port = 0;

async function start(stateFile: string, fixedPort = 0): Promise<void> {
  const cfg = loadConfig({
    RELAY_SECRET: SECRET, RELAY_SETUP_KEY: SETUP_KEY, STATE_FILE: stateFile,
    PUBLIC_URL: `http://127.0.0.1:${fixedPort || 1}`, TOOL_TIMEOUT_MS: '1500',
  } as NodeJS.ProcessEnv);
  relay = createRelay(cfg);
  await new Promise<void>(r => relay.server.listen(fixedPort, '127.0.0.1', () => r()));
  port = (relay.server.address() as AddressInfo).port;
  base = `http://127.0.0.1:${port}`;
  if (!fixedPort) {
    // Restart with the real port so issuer/resource URLs match.
    await relay.close();
    await start(stateFile, port);
  }
}

interface FakeDevice { ws: WebSocket; calls: Array<Record<string, unknown>>; cancels: string[]; pairCode(): Promise<string>; close(): Promise<void> }

async function connectDevice(token: string): Promise<FakeDevice> {
  const ws = new WebSocket(`ws://127.0.0.1:${port}/device/ws`, { headers: { Authorization: `Bearer ${token}` } });
  const calls: Array<Record<string, unknown>> = [];
  const cancels: string[] = [];
  const waiters: Array<(m: Record<string, unknown>) => void> = [];
  ws.on('message', raw => {
    const m = JSON.parse(raw.toString());
    waiters.splice(0).forEach(w => w(m));
    if (m.t === 'cancel') cancels.push(m.id);
    if (m.t !== 'call') return;
    calls.push(m);
    const reply = (body: Record<string, unknown>) => ws.send(JSON.stringify({ t: 'result', id: m.id, ...body }));
    switch (m.tool) {
      case 'device_info': reply({ ok: true, content: [{ type: 'text', text: JSON.stringify({ model: 'SM-S938B', sdk: 35 }) }] }); break;
      case 'capture_screen': reply({ ok: true, content: [{ type: 'image', data: Buffer.from('fakejpeg').toString('base64'), mimeType: 'image/jpeg' }, { type: 'script', text: 'dropped' }] }); break;
      case 'delete_file': reply({ ok: false, error: { code: 'denied', message: 'User denied the action on the phone' }, content: [] }); break;
      case 'get_ui_tree': /* never answers: exercises timeout + cancel */ break;
      default: reply({ ok: true, content: [{ type: 'text', text: JSON.stringify({ echo: m.tool, args: m.args, category: m.category }) }] });
    }
  });
  await new Promise<void>((res, rej) => { ws.once('open', () => res()); ws.once('unexpected-response', (_r, resp) => rej(new Error(`ws ${resp.statusCode}`))); ws.once('error', rej); });
  ws.send(JSON.stringify({ t: 'hello', proto: 1, app: 'test', info: { name: 'Galaxy test', model: 'SM-S938B' }, tools: TOOLS.map(t => t.name) }));
  return {
    ws, calls, cancels,
    pairCode: () => new Promise(res => {
      const w = (m: Record<string, unknown>) => { if (m.t === 'pair_code') res(String(m.code)); else waiters.push(w); };
      waiters.push(w);
      ws.send(JSON.stringify({ t: 'pair_request' }));
    }),
    close: () => new Promise(res => { ws.once('close', () => res()); ws.close(); }),
  };
}

async function form(url: string, body: Record<string, string>, headers: Record<string, string> = {}) {
  return fetch(url, { method: 'POST', redirect: 'manual', headers: { 'content-type': 'application/x-www-form-urlencoded', ...headers }, body: new URLSearchParams(body) });
}

function pkce() {
  const verifier = crypto.randomBytes(32).toString('base64url');
  return { verifier, challenge: crypto.createHash('sha256').update(verifier).digest('base64url') };
}

async function mcpClient(accessToken: string) {
  const client = new Client({ name: 'e2e', version: '1' });
  const transport = new StreamableHTTPClientTransport(new URL(`${base}/mcp`), { requestInit: { headers: { Authorization: `Bearer ${accessToken}` } } });
  await client.connect(transport);
  return client;
}

// Shared state across ordered tests
let deviceToken = '';
let device: FakeDevice;
let clientId = '';
let clientSecret = '';
let tokens: { access_token: string; refresh_token: string; expires_in: number };

before(async () => { await start(path.join(tmp, 'state.json')); });
after(async () => { await device?.close().catch(() => {}); await relay.close(); });

test('device registration requires the setup key', async () => {
  const bad = await fetch(`${base}/api/device/register`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ setup_key: 'nope', name: 'x' }) });
  assert.equal(bad.status, 403);
  const ok = await fetch(`${base}/api/device/register`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ setup_key: SETUP_KEY, name: 'Galaxy S25 Ultra' }) });
  assert.equal(ok.status, 201);
  const j = await ok.json() as { device_token: string; ws_url: string; mcp_url: string };
  assert.match(j.ws_url, /^ws:\/\/127\.0\.0\.1:\d+\/device\/ws$/);
  assert.equal(j.mcp_url, `${base}/mcp`);
  deviceToken = j.device_token;
});

test('websocket rejects bad credentials and accepts the device token', async () => {
  await assert.rejects(connectDevice('garbage'), /401/);
  device = await connectDevice(deviceToken);
});

test('unauthenticated MCP request gets 401 with resource metadata pointer', async () => {
  const r = await fetch(`${base}/mcp`, { method: 'POST', headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream' }, body: '{}' });
  assert.equal(r.status, 401);
  assert.match(r.headers.get('www-authenticate') ?? '', /resource_metadata="http:\/\/127\.0\.0\.1:\d+\/\.well-known\/oauth-protected-resource\/mcp"/);
  const prm = await (await fetch(`${base}/.well-known/oauth-protected-resource/mcp`)).json() as { resource: string; authorization_servers: string[] };
  assert.equal(prm.resource, `${base}/mcp`);
  const asm = await (await fetch(`${base}/.well-known/oauth-authorization-server`)).json() as Record<string, unknown>;
  assert.equal(asm.registration_endpoint, `${base}/register`);
  assert.deepEqual(asm.code_challenge_methods_supported, ['S256']);
});

test('dynamic client registration is restricted to allowed redirect hosts', async () => {
  const evil = await fetch(`${base}/register`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ redirect_uris: ['https://evil.example/cb'], client_name: 'evil' }) });
  assert.equal(evil.status, 400);
  const r = await fetch(`${base}/register`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ redirect_uris: [REDIRECT], client_name: 'Claude', token_endpoint_auth_method: 'client_secret_post', grant_types: ['authorization_code', 'refresh_token'] }) });
  assert.equal(r.status, 201);
  const c = await r.json() as { client_id: string; client_secret: string };
  assert.ok(c.client_id.startsWith('dp.'));
  assert.ok(c.client_secret);
  clientId = c.client_id; clientSecret = c.client_secret;
  const basic = await fetch(`${base}/register`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ redirect_uris: [REDIRECT], token_endpoint_auth_method: 'client_secret_basic' }) });
  assert.equal(((await basic.json()) as { token_endpoint_auth_method: string }).token_endpoint_auth_method, 'client_secret_post', 'unsupported auth method is substituted');
});

test('authorize -> pairing code -> token (PKCE), codes are single use', async () => {
  const { verifier, challenge } = pkce();
  const q = new URLSearchParams({ response_type: 'code', client_id: clientId, redirect_uri: REDIRECT, code_challenge: challenge, code_challenge_method: 'S256', state: 'st-123', scope: 'device', resource: `${base}/mcp` });
  const page = await fetch(`${base}/authorize?${q}`);
  assert.equal(page.status, 200);
  const html = await page.text();
  const req = /name="req" value="([^"]+)"/.exec(html)?.[1];
  assert.ok(req, 'pairing page carries signed request');

  const wrong = await form(`${base}/oauth/pair`, { req: req!, code: 'AAAA-AAAA' });
  assert.equal(wrong.status, 400);

  const code = await device.pairCode();
  assert.match(code, /^[A-Z2-9]{4}-[A-Z2-9]{4}$/);
  const ok = await form(`${base}/oauth/pair`, { req: req!, code: code.toLowerCase() });
  assert.equal(ok.status, 302);
  const loc = new URL(ok.headers.get('location')!);
  assert.equal(loc.origin + loc.pathname, REDIRECT);
  assert.equal(loc.searchParams.get('state'), 'st-123');
  const authCode = loc.searchParams.get('code')!;

  const again = await form(`${base}/oauth/pair`, { req: req!, code });
  assert.equal(again.status, 400, 'pairing code is single use');

  const badPkce = await form(`${base}/token`, { grant_type: 'authorization_code', code: authCode, code_verifier: 'x'.repeat(43), redirect_uri: REDIRECT, client_id: clientId, client_secret: clientSecret });
  assert.equal(badPkce.status, 400);

  const tok = await form(`${base}/token`, { grant_type: 'authorization_code', code: authCode, code_verifier: verifier, redirect_uri: REDIRECT, client_id: clientId, client_secret: clientSecret, resource: `${base}/mcp` });
  assert.equal(tok.status, 200, await tok.clone().text());
  tokens = await tok.json() as typeof tokens;
  assert.ok(tokens.access_token && tokens.refresh_token);

  const reuse = await form(`${base}/token`, { grant_type: 'authorization_code', code: authCode, code_verifier: verifier, redirect_uri: REDIRECT, client_id: clientId, client_secret: clientSecret });
  assert.equal(reuse.status, 400);
});

test('MCP: tools/list, relay-local status, routed calls, images, errors, timeout+cancel', async () => {
  const client = await mcpClient(tokens.access_token);
  const list = await client.listTools();
  assert.equal(list.tools.length, TOOLS.length);
  const names = list.tools.map(t => t.name);
  for (const n of ['get_ui_tree', 'browser_eval', 'eruda_inspect_network', 'capture_screen', 'delete_file']) assert.ok(names.includes(n), n);
  assert.equal(list.tools.find(t => t.name === 'delete_file')!.annotations?.destructiveHint, true);
  assert.equal(list.tools.find(t => t.name === 'get_ui_tree')!.annotations?.readOnlyHint, true);

  const st = await client.callTool({ name: 'device_status', arguments: {} });
  const status = JSON.parse((st.content as Array<{ text: string }>)[0]!.text);
  assert.equal(status.online, true);
  assert.equal(status.name, 'Galaxy test');

  const info = await client.callTool({ name: 'device_info', arguments: {} });
  assert.equal(info.isError, undefined);
  assert.match((info.content as Array<{ text: string }>)[0]!.text, /SM-S938B/);

  const tap = await client.callTool({ name: 'tap_element', arguments: { text_contains: 'Settings' } });
  const echoed = JSON.parse((tap.content as Array<{ text: string }>)[0]!.text);
  assert.deepEqual(echoed, { echo: 'tap_element', args: { text_contains: 'Settings' }, category: 'normal' });

  const shot = await client.callTool({ name: 'capture_screen', arguments: { max_dimension: 800 } });
  const content = shot.content as Array<{ type: string; mimeType?: string }>;
  assert.equal(content.length, 1, 'unknown content types from the device are dropped');
  assert.equal(content[0]!.type, 'image');
  assert.equal(content[0]!.mimeType, 'image/jpeg');

  const del = await client.callTool({ name: 'delete_file', arguments: { path: 'Docs/a.txt' } });
  assert.equal(del.isError, true);
  assert.match((del.content as Array<{ text: string }>)[0]!.text, /denied/);

  const invalid = await client.callTool({ name: 'tap_coordinates', arguments: { x: -5, y: 'a' } });
  assert.equal(invalid.isError, true, 'schema validation rejects bad input before reaching the device');

  const t0 = Date.now();
  const slow = await client.callTool({ name: 'get_ui_tree', arguments: {} });
  assert.equal(slow.isError, true);
  assert.match((slow.content as Array<{ text: string }>)[0]!.text, /timeout/);
  assert.ok(Date.now() - t0 >= 1400);
  await new Promise(r => setTimeout(r, 50));
  assert.equal(device.cancels.length, 1, 'device receives cancel on timeout');
  await client.close();
});

test('offline device produces an honest error, reconnect restores service', async () => {
  await device.close();
  await new Promise(r => setTimeout(r, 100));
  const client = await mcpClient(tokens.access_token);
  const st = JSON.parse(((await client.callTool({ name: 'device_status', arguments: {} })).content as Array<{ text: string }>)[0]!.text);
  assert.equal(st.online, false);
  assert.ok(st.offline_since);
  const r = await client.callTool({ name: 'device_info', arguments: {} });
  assert.equal(r.isError, true);
  assert.match((r.content as Array<{ text: string }>)[0]!.text, /device_offline/);
  device = await connectDevice(deviceToken);
  const r2 = await client.callTool({ name: 'device_info', arguments: {} });
  assert.equal(r2.isError, undefined);
  await client.close();
});

test('refresh token rotation, reuse detection revokes the grant', async () => {
  const r1 = await form(`${base}/token`, { grant_type: 'refresh_token', refresh_token: tokens.refresh_token, client_id: clientId, client_secret: clientSecret });
  assert.equal(r1.status, 200);
  const t2 = await r1.json() as typeof tokens;
  assert.notEqual(t2.refresh_token, tokens.refresh_token);
  // A concurrent duplicate refresh within the grace window is tolerated.
  const dup = await form(`${base}/token`, { grant_type: 'refresh_token', refresh_token: tokens.refresh_token, client_id: clientId, client_secret: clientSecret });
  assert.equal(dup.status, 200, 'grace window allows a near-simultaneous duplicate refresh');
  // Outside the grace window the same token is treated as stolen.
  const realNow = Date.now;
  Date.now = () => realNow() + 61_000;
  const reuse = await form(`${base}/token`, { grant_type: 'refresh_token', refresh_token: tokens.refresh_token, client_id: clientId, client_secret: clientSecret });
  Date.now = realNow;
  assert.equal(reuse.status, 400);
  assert.equal(((await reuse.json()) as { error: string }).error, 'invalid_grant');
  const denied = await fetch(`${base}/mcp`, { method: 'POST', headers: { authorization: `Bearer ${t2.access_token}`, 'content-type': 'application/json', accept: 'application/json, text/event-stream' }, body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/list' }) });
  assert.equal(denied.status, 401, 'reuse detection revoked all grants for the device');
});

test('re-pair, then "revoke sessions" from the phone cuts Claude off', async () => {
  const { verifier, challenge } = pkce();
  const q = new URLSearchParams({ response_type: 'code', client_id: clientId, redirect_uri: REDIRECT, code_challenge: challenge, code_challenge_method: 'S256' });
  const req = /name="req" value="([^"]+)"/.exec(await (await fetch(`${base}/authorize?${q}`)).text())![1]!;
  const loc = new URL((await form(`${base}/oauth/pair`, { req, code: await device.pairCode() })).headers.get('location')!);
  tokens = await (await form(`${base}/token`, { grant_type: 'authorization_code', code: loc.searchParams.get('code')!, code_verifier: verifier, client_id: clientId, client_secret: clientSecret })).json() as typeof tokens;
  const client = await mcpClient(tokens.access_token);
  assert.ok((await client.listTools()).tools.length > 0);
  await client.close();

  await new Promise<void>(res => { device.ws.once('message', () => res()); device.ws.send(JSON.stringify({ t: 'revoke_sessions' })); });
  const denied = await fetch(`${base}/mcp`, { method: 'POST', headers: { authorization: `Bearer ${tokens.access_token}`, 'content-type': 'application/json', accept: 'application/json, text/event-stream' }, body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/list' }) });
  assert.equal(denied.status, 401);
});

test('relay restart with wiped state: signed device credential still connects', async () => {
  await device.close();
  const p = port;
  await relay.close();
  const fresh = path.join(tmp, 'fresh-state.json');
  await start(fresh, p);
  device = await connectDevice(deviceToken);
  await new Promise(r => setTimeout(r, 100));
  assert.equal(relay.hub.isOnline(relay.store.listDevices()[0]!.id), true);
});

test('public client (DCR with token_endpoint_auth_method none, as Claude registers) and loopback ports', async () => {
  const r = await fetch(`${base}/register`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ redirect_uris: ['http://localhost/callback', 'http://127.0.0.1/callback'], client_name: 'Claude Code', token_endpoint_auth_method: 'none' }) });
  assert.equal(r.status, 201);
  const c = await r.json() as { client_id: string; client_secret?: string };
  assert.equal(c.client_secret, undefined);
  const { verifier, challenge } = pkce();
  const q = new URLSearchParams({ response_type: 'code', client_id: c.client_id, redirect_uri: 'http://localhost:53682/callback', code_challenge: challenge, code_challenge_method: 'S256', state: 'x' });
  const page = await fetch(`${base}/authorize?${q}`);
  assert.equal(page.status, 200, 'loopback redirect matches regardless of port');
  const req = /name="req" value="([^"]+)"/.exec(await page.text())![1]!;
  const loc = new URL((await form(`${base}/oauth/pair`, { req, code: await device.pairCode() })).headers.get('location')!);
  assert.equal(loc.port, '53682');
  const tok = await form(`${base}/token`, { grant_type: 'authorization_code', code: loc.searchParams.get('code')!, code_verifier: verifier, client_id: c.client_id, redirect_uri: 'http://localhost:53682/callback' });
  assert.equal(tok.status, 200, await tok.clone().text());
});

test('tool catalog matches the Android executor', () => {
  const kt = path.resolve(import.meta.dirname, '../../android/app/src/main/java/dev/droidpilot/agent/ToolCatalog.kt');
  if (!fs.existsSync(kt)) return;
  const src = fs.readFileSync(kt, 'utf8');
  const deviceTools = new Set([...src.matchAll(/"([a-z_]+)"\s+to\s+Category\./g)].map(m => m[1]));
  const relayTools = TOOLS.filter(t => !t.local).map(t => t.name);
  for (const n of relayTools) assert.ok(deviceTools.has(n), `Android ToolCatalog is missing ${n}`);
  for (const n of deviceTools) assert.ok(relayTools.includes(n!), `relay is missing ${n}`);
  for (const t of TOOLS.filter(t => !t.local)) {
    const m = new RegExp(`"${t.name}"\\s+to\\s+Category\\.(\\w+)`).exec(src);
    assert.equal(m?.[1]?.toLowerCase(), t.category, `category mismatch for ${t.name}`);
  }
});
