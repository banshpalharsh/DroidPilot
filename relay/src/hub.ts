import crypto from 'node:crypto';
import type { IncomingMessage } from 'node:http';
import { WebSocketServer, WebSocket } from 'ws';
import type { RelayConfig } from './config.js';
import type { Store, DeviceRecord } from './store.js';
import { TokenSigner, randomId } from './tokens.js';
import { RateLimiter } from './ratelimit.js';

export const PROTOCOL_VERSION = 1;

export interface ToolContent {
  type: 'text' | 'image';
  text?: string;
  data?: string;
  mimeType?: string;
}

export interface CallResult {
  ok: boolean;
  content: ToolContent[];
  structured?: Record<string, unknown>;
  error?: { code: string; message: string };
}

interface Pending {
  resolve: (r: CallResult) => void;
  timer: NodeJS.Timeout;
  tool: string;
  startedAt: number;
}

interface Conn {
  ws: WebSocket;
  deviceId: string;
  connectedAt: number;
  lastMessageAt: number;
  alive: boolean;
  hello?: Record<string, unknown>;
  pending: Map<string, Pending>;
}

const PAIR_ALPHABET = 'ABCDEFGHJKMNPQRSTUVWXYZ23456789';

export class DeviceOfflineError extends Error {}

export class DeviceHub {
  readonly wss: WebSocketServer;
  private readonly conns = new Map<string, Conn>();
  private readonly pairCodes = new Map<string, { deviceId: string; exp: number }>();
  private readonly lastOffline = new Map<string, number>();
  private readonly connectLimiter = new RateLimiter(30, 60_000);
  private heartbeat: NodeJS.Timeout;

  constructor(
    private readonly cfg: RelayConfig,
    private readonly store: Store,
    private readonly signer: TokenSigner,
  ) {
    this.wss = new WebSocketServer({ noServer: true, maxPayload: 16 * 1024 * 1024 });
    this.heartbeat = setInterval(() => this.sweep(), 20_000);
    this.heartbeat.unref();
  }

  close(): void {
    clearInterval(this.heartbeat);
    for (const c of this.conns.values()) c.ws.close(1001, 'relay shutting down');
    this.wss.close();
  }

  // ---------------- device credentials ----------------

  issueDeviceToken(d: DeviceRecord, version = d.tokenVersion): string {
    return this.signer.sign('device', { typ: 'dev', sub: d.id, tv: version, iat: Math.floor(Date.now() / 1000) });
  }

  /** Verifies a device credential, re-creating the record if the state file was lost. */
  authenticateDevice(token: string | undefined): DeviceRecord | null {
    const p = this.signer.verify<{ typ: string; sub: string; tv: number }>('device', token);
    if (!p || p.typ !== 'dev' || typeof p.sub !== 'string') return null;
    let d = this.store.getDevice(p.sub);
    if (!d) {
      d = { id: p.sub, name: 'Android device', createdAt: Date.now(), tokenVersion: p.tv, oauthVersion: 0, revoked: false };
      this.store.putDevice(d);
      this.store.audit({ deviceId: d.id, kind: 'device.restored', detail: { reason: 'record missing; restored from signed credential' } });
    }
    if (d.revoked) return null;
    if (p.tv === d.tokenVersion) return d;
    if (d.pendingTokenVersion !== undefined && p.tv === d.pendingTokenVersion) {
      d.tokenVersion = d.pendingTokenVersion;
      delete d.pendingTokenVersion;
      this.store.putDevice(d);
      return d;
    }
    return null;
  }

  // ---------------- websocket lifecycle ----------------

  handleUpgrade(req: IncomingMessage, socket: import('node:stream').Duplex, head: Buffer): void {
    const ip = (req.headers['x-forwarded-for']?.toString().split(',')[0] ?? req.socket.remoteAddress ?? 'unknown').trim();
    if (!this.connectLimiter.take(ip)) {
      socket.write('HTTP/1.1 429 Too Many Requests\r\nConnection: close\r\n\r\n');
      socket.destroy();
      return;
    }
    const auth = req.headers['authorization'];
    const token = typeof auth === 'string' && auth.startsWith('Bearer ') ? auth.slice(7) : undefined;
    const device = this.authenticateDevice(token);
    if (!device) {
      socket.write('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n');
      socket.destroy();
      this.store.audit({ kind: 'device.auth_failed', detail: { ip } });
      return;
    }
    this.wss.handleUpgrade(req, socket, head, ws => this.attach(ws, device, ip));
  }

  private attach(ws: WebSocket, device: DeviceRecord, ip: string): void {
    const prev = this.conns.get(device.id);
    if (prev) {
      this.failAll(prev, 'device_reconnected', 'Device reconnected; in-flight request was lost');
      prev.ws.close(4009, 'replaced by newer connection');
    }
    const conn: Conn = { ws, deviceId: device.id, connectedAt: Date.now(), lastMessageAt: Date.now(), alive: true, pending: new Map() };
    this.conns.set(device.id, conn);
    device.lastSeen = Date.now();
    this.store.putDevice(device);
    this.store.audit({ deviceId: device.id, kind: 'device.connected', detail: { ip } });
    this.send(conn, { t: 'welcome', proto: PROTOCOL_VERSION, deviceId: device.id, relayVersion: this.cfg.version, serverTime: Date.now() });

    ws.on('pong', () => { conn.alive = true; });
    ws.on('message', (raw, isBinary) => {
      conn.alive = true;
      conn.lastMessageAt = Date.now();
      if (isBinary) return;
      let msg: Record<string, unknown>;
      try { msg = JSON.parse(raw.toString()); } catch { return; }
      this.onMessage(conn, msg);
    });
    ws.on('close', (code) => {
      if (this.conns.get(device.id) === conn) {
        this.conns.delete(device.id);
        this.lastOffline.set(device.id, Date.now());
        this.store.audit({ deviceId: device.id, kind: 'device.disconnected', detail: { code } });
      }
      this.failAll(conn, 'device_offline', 'Device disconnected before responding');
    });
    ws.on('error', () => { /* close follows */ });
  }

  private onMessage(conn: Conn, msg: Record<string, unknown>): void {
    const device = this.store.getDevice(conn.deviceId);
    if (!device || device.revoked) { conn.ws.close(4003, 'revoked'); return; }
    switch (msg.t) {
      case 'hello': {
        conn.hello = msg;
        const info = (msg.info && typeof msg.info === 'object') ? msg.info as Record<string, unknown> : {};
        device.info = { ...info, app: msg.app, tools: Array.isArray(msg.tools) ? msg.tools.length : undefined };
        if (typeof info.name === 'string' && info.name.length <= 64) device.name = info.name;
        this.store.putDevice(device);
        break;
      }
      case 'hb':
        device.lastSeen = Date.now();
        this.send(conn, { t: 'hb_ack', ts: msg.ts ?? null, serverTime: Date.now() });
        break;
      case 'result': {
        const id = String(msg.id ?? '');
        const p = conn.pending.get(id);
        if (!p) return; // late, duplicate or replayed result: ignore
        conn.pending.delete(id);
        clearTimeout(p.timer);
        p.resolve(this.sanitizeResult(msg));
        break;
      }
      case 'pair_request': {
        const code = this.newPairCode(conn.deviceId);
        this.send(conn, { t: 'pair_code', code, expiresAt: Date.now() + this.cfg.pairingCodeTtlSec * 1000 });
        this.store.audit({ deviceId: conn.deviceId, kind: 'pairing.code_issued', detail: {} });
        break;
      }
      case 'revoke_sessions':
        device.oauthVersion += 1;
        this.store.putDevice(device);
        this.store.audit({ deviceId: device.id, kind: 'oauth.sessions_revoked', detail: {} });
        this.send(conn, { t: 'sessions_revoked' });
        break;
      case 'rotate_request': {
        device.pendingTokenVersion = device.tokenVersion + 1;
        this.store.putDevice(device);
        this.send(conn, { t: 'rotated', token: this.issueDeviceToken(device, device.pendingTokenVersion) });
        this.store.audit({ deviceId: device.id, kind: 'device.token_rotated', detail: {} });
        break;
      }
      case 'unregister':
        device.revoked = true;
        this.store.putDevice(device);
        this.store.audit({ deviceId: device.id, kind: 'device.revoked', detail: { by: 'device' } });
        conn.ws.close(4003, 'revoked');
        break;
      case 'status_request':
        this.send(conn, {
          t: 'status',
          audit: this.store.recentAudit(device.id, 30),
          oauthVersion: device.oauthVersion,
        });
        break;
      default:
        break;
    }
  }

  private sanitizeResult(msg: Record<string, unknown>): CallResult {
    const ok = msg.ok === true;
    const raw = Array.isArray(msg.content) ? msg.content : [];
    const content: ToolContent[] = [];
    let bytes = 0;
    for (const c of raw as Record<string, unknown>[]) {
      if (c?.type === 'text' && typeof c.text === 'string') {
        bytes += c.text.length;
        content.push({ type: 'text', text: c.text });
      } else if (c?.type === 'image' && typeof c.data === 'string' && typeof c.mimeType === 'string'
        && /^image\/(png|jpeg|webp)$/.test(c.mimeType)) {
        bytes += c.data.length;
        content.push({ type: 'image', data: c.data, mimeType: c.mimeType });
      }
    }
    if (bytes > this.cfg.maxResultBytes) {
      return { ok: false, content: [], error: { code: 'result_too_large', message: `Device result was ${bytes} bytes; limit is ${this.cfg.maxResultBytes}. Narrow the request (selector, max_depth, max_dimension).` } };
    }
    const err = msg.error as { code?: unknown; message?: unknown } | undefined;
    return {
      ok,
      content,
      structured: msg.structured && typeof msg.structured === 'object' ? msg.structured as Record<string, unknown> : undefined,
      error: ok ? undefined : { code: String(err?.code ?? 'device_error'), message: String(err?.message ?? 'Device reported an error') },
    };
  }

  private send(conn: Conn, msg: Record<string, unknown>): boolean {
    if (conn.ws.readyState !== WebSocket.OPEN) return false;
    conn.ws.send(JSON.stringify(msg));
    return true;
  }

  private failAll(conn: Conn, code: string, message: string): void {
    for (const [id, p] of conn.pending) {
      clearTimeout(p.timer);
      p.resolve({ ok: false, content: [], error: { code, message } });
      conn.pending.delete(id);
    }
  }

  private sweep(): void {
    for (const conn of this.conns.values()) {
      if (!conn.alive) {
        // Missed a full heartbeat interval: treat as dead rather than pretending it is online.
        conn.ws.terminate();
        continue;
      }
      conn.alive = false;
      try { conn.ws.ping(); } catch { /* ignore */ }
    }
    const now = Date.now();
    for (const [code, v] of this.pairCodes) if (v.exp < now) this.pairCodes.delete(code);
  }

  // ---------------- pairing ----------------

  private newPairCode(deviceId: string): string {
    // Only one live code per device.
    for (const [code, v] of this.pairCodes) if (v.deviceId === deviceId) this.pairCodes.delete(code);
    let code = '';
    for (let i = 0; i < 8; i++) code += PAIR_ALPHABET[crypto.randomInt(PAIR_ALPHABET.length)];
    const formatted = `${code.slice(0, 4)}-${code.slice(4)}`;
    this.pairCodes.set(formatted, { deviceId, exp: Date.now() + this.cfg.pairingCodeTtlSec * 1000 });
    return formatted;
  }

  /** Consumes a pairing code. Returns the device id or null. */
  redeemPairCode(input: string): string | null {
    const norm = input.toUpperCase().replace(/[^A-Z0-9]/g, '');
    if (norm.length !== 8) return null;
    const key = `${norm.slice(0, 4)}-${norm.slice(4)}`;
    const v = this.pairCodes.get(key);
    if (!v) return null;
    this.pairCodes.delete(key);
    if (v.exp < Date.now()) return null;
    return v.deviceId;
  }

  // ---------------- tool calls ----------------

  status(deviceId: string): Record<string, unknown> {
    const conn = this.conns.get(deviceId);
    const d = this.store.getDevice(deviceId);
    return {
      device_id: deviceId,
      name: d?.name ?? null,
      online: !!conn && conn.ws.readyState === WebSocket.OPEN,
      connected_since: conn ? new Date(conn.connectedAt).toISOString() : null,
      last_message: conn ? new Date(conn.lastMessageAt).toISOString() : null,
      last_seen: d?.lastSeen ? new Date(d.lastSeen).toISOString() : null,
      offline_since: !conn && this.lastOffline.has(deviceId) ? new Date(this.lastOffline.get(deviceId)!).toISOString() : null,
      in_flight_requests: conn?.pending.size ?? 0,
      app_version: conn?.hello?.app ?? null,
      device_info: d?.info ?? null,
      revoked: d?.revoked ?? false,
    };
  }

  isOnline(deviceId: string): boolean {
    const c = this.conns.get(deviceId);
    return !!c && c.ws.readyState === WebSocket.OPEN;
  }

  async call(deviceId: string, tool: string, args: unknown, category: string, timeoutMs: number, signal?: AbortSignal): Promise<CallResult> {
    const conn = this.conns.get(deviceId);
    if (!conn || conn.ws.readyState !== WebSocket.OPEN) {
      const since = this.lastOffline.get(deviceId);
      throw new DeviceOfflineError(
        `Device is offline${since ? ` since ${new Date(since).toISOString()}` : ''}. Open DroidPilot on the phone and press Start Agent.`,
      );
    }
    const id = randomId(12);
    const startedAt = Date.now();
    const result = await new Promise<CallResult>((resolve) => {
      const timer = setTimeout(() => {
        conn.pending.delete(id);
        this.send(conn, { t: 'cancel', id, reason: 'timeout' });
        resolve({ ok: false, content: [], error: { code: 'timeout', message: `Device did not answer within ${timeoutMs} ms` } });
      }, timeoutMs);
      conn.pending.set(id, { resolve, timer, tool, startedAt });
      signal?.addEventListener('abort', () => {
        const p = conn.pending.get(id);
        if (!p) return;
        clearTimeout(p.timer);
        conn.pending.delete(id);
        this.send(conn, { t: 'cancel', id, reason: 'client_cancelled' });
        resolve({ ok: false, content: [], error: { code: 'cancelled', message: 'Request cancelled by client' } });
      }, { once: true });
      const sent = this.send(conn, { t: 'call', id, tool, args: args ?? {}, category, deadline: startedAt + timeoutMs });
      if (!sent) {
        clearTimeout(timer);
        conn.pending.delete(id);
        resolve({ ok: false, content: [], error: { code: 'device_offline', message: 'Connection closed while sending request' } });
      }
    });
    this.store.audit({ deviceId, kind: 'tool.call', detail: { tool, category, ok: result.ok, ms: Date.now() - startedAt, error: result.error?.code } });
    return result;
  }
}
