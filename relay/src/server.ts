import http from 'node:http';
import express, { type Request, type Response, type NextFunction } from 'express';
import { mcpAuthRouter, getOAuthProtectedResourceMetadataUrl } from '@modelcontextprotocol/sdk/server/auth/router.js';
import { requireBearerAuth } from '@modelcontextprotocol/sdk/server/auth/middleware/bearerAuth.js';
import { StreamableHTTPServerTransport } from '@modelcontextprotocol/sdk/server/streamableHttp.js';
import type { RelayConfig } from './config.js';
import { Store } from './store.js';
import { TokenSigner, randomId, safeEqual } from './tokens.js';
import { DeviceHub } from './hub.js';
import { PairingOAuthProvider, SCOPE, escapeHtml } from './oauth.js';
import { buildMcpServer } from './mcp.js';
import { RateLimiter } from './ratelimit.js';

export interface Relay {
  app: express.Express;
  server: http.Server;
  hub: DeviceHub;
  store: Store;
  provider: PairingOAuthProvider;
  close(): Promise<void>;
}

function clientIp(req: Request): string {
  return req.ip ?? req.socket.remoteAddress ?? 'unknown';
}

function limit(rl: RateLimiter, keyFn: (req: Request) => string) {
  return (req: Request, res: Response, next: NextFunction) => {
    if (!rl.take(keyFn(req))) {
      res.status(429).setHeader('Retry-After', '60').json({ error: 'rate_limited', error_description: 'Too many requests' });
      return;
    }
    next();
  };
}

export function createRelay(cfg: RelayConfig): Relay {
  const store = new Store(cfg.stateFile);
  const signer = new TokenSigner(cfg.secret);
  const hub = new DeviceHub(cfg, store, signer);
  const provider = new PairingOAuthProvider(cfg, store, signer);
  const mcpUrl = provider.resourceUrl;

  const app = express();
  app.set('trust proxy', Number(process.env.TRUST_PROXY_HOPS ?? 1));
  app.disable('x-powered-by');
  app.use((_req, res, next) => {
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('Referrer-Policy', 'no-referrer');
    if (cfg.publicUrl.protocol === 'https:') res.setHeader('Strict-Transport-Security', 'max-age=31536000');
    next();
  });

  // ---- OAuth 2.1 authorization server + protected resource metadata (SDK) ----
  app.use(mcpAuthRouter({
    provider,
    issuerUrl: new URL(cfg.publicUrl.href.replace(/\/$/, '')),
    resourceServerUrl: mcpUrl,
    scopesSupported: [SCOPE],
    resourceName: 'DroidPilot',
    clientRegistrationOptions: { clientIdGeneration: false, clientSecretExpirySeconds: 0 },
  }));

  // ---- Pairing form submission (second half of /authorize) ----
  const pairIpLimiter = new RateLimiter(10, 10 * 60_000);
  const pairGlobalLimiter = new RateLimiter(100, 10 * 60_000);
  app.post('/oauth/pair', express.urlencoded({ extended: false, limit: '16kb' }), (req, res) => {
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('Content-Security-Policy', "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'");
    const signedReq = typeof req.body?.req === 'string' ? req.body.req : '';
    const pr = provider.decodePairRequest(signedReq);
    if (!pr) {
      res.status(400).type('html').send('<p>Authorization request expired. Go back to Claude and start the connection again.</p>');
      return;
    }
    const client = { client_name: undefined as string | undefined };
    if (!pairIpLimiter.take(clientIp(req)) || !pairGlobalLimiter.take('global')) {
      res.status(429).type('html').send(provider.renderPairPage(signedReq, client, pr.ru, 'Too many attempts. Wait 10 minutes.'));
      return;
    }
    const deviceId = hub.redeemPairCode(String(req.body?.code ?? ''));
    if (!deviceId) {
      store.audit({ kind: 'pairing.failed', detail: { ip: clientIp(req) } });
      res.status(400).type('html').send(provider.renderPairPage(signedReq, client, pr.ru, 'Invalid or expired code. Generate a new one in DroidPilot.'));
      return;
    }
    try {
      res.redirect(302, provider.completePairing(pr, deviceId));
    } catch (e) {
      res.status(400).type('html').send(provider.renderPairPage(signedReq, client, pr.ru, (e as Error).message));
    }
  });

  // ---- Device registration (phone, once, with the setup key) ----
  const registerLimiter = new RateLimiter(10, 60 * 60_000);
  app.post('/api/device/register', limit(registerLimiter, clientIp), express.json({ limit: '16kb' }), (req, res) => {
    const key = typeof req.body?.setup_key === 'string' ? req.body.setup_key : '';
    if (!safeEqual(key, cfg.setupKey)) {
      store.audit({ kind: 'device.register_denied', detail: { ip: clientIp(req) } });
      res.status(403).json({ error: 'invalid_setup_key' });
      return;
    }
    const name = typeof req.body?.name === 'string' ? req.body.name.slice(0, 64) : 'Android device';
    const d = { id: 'dev_' + randomId(12), name, createdAt: Date.now(), tokenVersion: 1, oauthVersion: 1, revoked: false };
    store.putDevice(d);
    store.audit({ deviceId: d.id, kind: 'device.registered', detail: { name, ip: clientIp(req) } });
    res.status(201).json({ device_id: d.id, device_token: hub.issueDeviceToken(d), ws_url: new URL('device/ws', cfg.publicUrl).href.replace(/^http/, 'ws'), mcp_url: mcpUrl.href });
  });

  // ---- MCP Streamable HTTP endpoint ----
  const bearer = requireBearerAuth({
    verifier: provider,
    requiredScopes: [SCOPE],
    resourceMetadataUrl: getOAuthProtectedResourceMetadataUrl(mcpUrl),
    expectedResource: mcpUrl,
  });
  const mcpLimiter = new RateLimiter(240, 60_000);
  app.post('/mcp', bearer, limit(mcpLimiter, req => String(req.auth?.extra?.deviceId ?? clientIp(req))), express.json({ limit: '4mb' }), async (req, res) => {
    const deviceId = String(req.auth!.extra!.deviceId);
    const server = buildMcpServer(cfg, hub, deviceId);
    const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined, enableJsonResponse: true });
    res.on('close', () => { void transport.close(); void server.close(); });
    try {
      await server.connect(transport);
      await transport.handleRequest(req, res, req.body);
    } catch (e) {
      console.error(JSON.stringify({ level: 'error', msg: 'mcp request failed', error: String(e) }));
      if (!res.headersSent) res.status(500).json({ jsonrpc: '2.0', error: { code: -32603, message: 'Internal error' }, id: null });
    }
  });
  const notAllowed = (_req: Request, res: Response) => {
    res.status(405).setHeader('Allow', 'POST').json({ jsonrpc: '2.0', error: { code: -32000, message: 'Method not allowed (stateless server: POST only)' }, id: null });
  };
  app.get('/mcp', bearer, notAllowed);
  app.delete('/mcp', bearer, notAllowed);

  app.get('/healthz', (_req, res) => { res.json({ ok: true, version: cfg.version, devices_online: store.listDevices().filter(d => hub.isOnline(d.id)).length }); });
  app.get('/', (_req, res) => {
    res.type('html').send(`<!doctype html><meta name=viewport content="width=device-width"><title>DroidPilot relay</title>
<body style="font:16px system-ui;background:#0d1117;color:#e6edf3;padding:24px;max-width:640px;margin:auto">
<h1>DroidPilot relay ${escapeHtml(cfg.version)}</h1><p>MCP endpoint for Claude custom connectors:</p>
<pre style="background:#161b22;padding:12px;border-radius:8px">${escapeHtml(mcpUrl.href)}</pre>
<p>Pair a phone from the DroidPilot app first. See CLAUDE_SETUP.md.</p></body>`);
  });

  const server = http.createServer(app);
  server.on('upgrade', (req, socket, head) => {
    const url = new URL(req.url ?? '/', 'http://x');
    if (url.pathname === '/device/ws') hub.handleUpgrade(req, socket, head);
    else socket.destroy();
  });
  // Keep-alive slightly above typical load-balancer idle timeouts.
  server.keepAliveTimeout = 65_000;
  server.headersTimeout = 66_000;

  return {
    app, server, hub, store, provider,
    async close() {
      hub.close();
      store.flush();
      await new Promise<void>(r => server.close(() => r()));
    },
  };
}
