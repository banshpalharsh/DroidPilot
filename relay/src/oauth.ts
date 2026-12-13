import type { Response } from 'express';
import type { OAuthServerProvider, AuthorizationParams } from '@modelcontextprotocol/sdk/server/auth/provider.js';
import type { OAuthRegisteredClientsStore } from '@modelcontextprotocol/sdk/server/auth/clients.js';
import type { OAuthClientInformationFull, OAuthTokens, OAuthTokenRevocationRequest } from '@modelcontextprotocol/sdk/shared/auth.js';
import type { AuthInfo } from '@modelcontextprotocol/sdk/server/auth/types.js';
import { InvalidClientMetadataError, InvalidGrantError, InvalidTokenError, InvalidTargetError } from '@modelcontextprotocol/sdk/server/auth/errors.js';
import type { RelayConfig } from './config.js';
import type { Store } from './store.js';
import { TokenSigner, UsedIds, nowSec, randomId } from './tokens.js';

export const SCOPE = 'device';
const REFRESH_GRACE_MS = 60_000;

interface ClientClaims { typ: 'client'; r: string[]; n?: string; m: string; iat: number }
interface PairReqClaims { typ: 'pairreq'; cid: string; ru: string; cc: string; st?: string; sc: string[]; exp: number }
interface CodeClaims { typ: 'code'; cid: string; ru: string; cc: string; dev: string; ov: number; sc: string[]; jti: string; exp: number }
interface AccessClaims { typ: 'at'; cid: string; dev: string; ov: number; sc: string[]; exp: number }
interface RefreshClaims { typ: 'rt'; cid: string; dev: string; ov: number; sc: string[]; jti: string; exp: number }

export function escapeHtml(s: string): string {
  return s.replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]!));
}

export class PairingOAuthProvider implements OAuthServerProvider {
  private readonly usedCodes = new UsedIds();
  private readonly usedRefresh = new UsedIds();
  readonly resourceUrl: URL;

  constructor(private readonly cfg: RelayConfig, private readonly store: Store, private readonly signer: TokenSigner) {
    this.resourceUrl = new URL('mcp', cfg.publicUrl);
  }

  // ---- Dynamic client registration, stateless: the client_id itself is signed metadata ----
  get clientsStore(): OAuthRegisteredClientsStore {
    return {
      getClient: async (clientId: string) => this.decodeClient(clientId),
      registerClient: async (client) => {
        const uris = (client.redirect_uris ?? []).map(String);
        if (uris.length === 0 || uris.length > 5) throw new InvalidClientMetadataError('1 to 5 redirect_uris required');
        for (const u of uris) this.assertRedirectAllowed(u);
        // The token endpoint supports 'none' (public, PKCE-only; how Claude registers) and 'client_secret_post'.
        // RFC 7591 lets the server substitute; the response tells the client which method to use.
        const method = client.token_endpoint_auth_method === 'none' ? 'none' : 'client_secret_post';
        const claims: ClientClaims = { typ: 'client', r: uris, n: client.client_name?.slice(0, 80), m: method, iat: nowSec() };
        const clientId = 'dp.' + this.signer.sign('client', claims as unknown as Record<string, unknown>);
        const full = this.decodeClient(clientId)!;
        this.store.audit({ kind: 'oauth.client_registered', detail: { name: claims.n ?? null, redirect_hosts: uris.map(u => new URL(u).host) } });
        return full;
      },
    };
  }

  private decodeClient(clientId: string): OAuthClientInformationFull | undefined {
    if (!clientId.startsWith('dp.')) return undefined;
    const c = this.signer.verify<ClientClaims & Record<string, unknown>>('client', clientId.slice(3));
    if (!c || c.typ !== 'client') return undefined;
    const isPublic = c.m === 'none';
    return {
      client_id: clientId,
      client_id_issued_at: c.iat,
      client_name: c.n,
      redirect_uris: c.r,
      token_endpoint_auth_method: c.m,
      grant_types: ['authorization_code', 'refresh_token'],
      response_types: ['code'],
      ...(isPublic ? {} : { client_secret: this.signer.derive('client_secret', clientId), client_secret_expires_at: 0 }),
    } as OAuthClientInformationFull;
  }

  private assertRedirectAllowed(uri: string): void {
    let u: URL;
    try { u = new URL(uri); } catch { throw new InvalidClientMetadataError(`Invalid redirect_uri ${uri}`); }
    const host = u.hostname.toLowerCase();
    const loopback = host === 'localhost' || host === '127.0.0.1' || host === '[::1]';
    if (!loopback && u.protocol !== 'https:') throw new InvalidClientMetadataError('redirect_uri must use https');
    const allowed = this.cfg.allowedRedirectHosts.some(h => host === h || host.endsWith('.' + h));
    if (!allowed) throw new InvalidClientMetadataError(`redirect_uri host ${host} is not allowed on this relay (ALLOWED_REDIRECT_HOSTS)`);
  }

  // ---- Authorization: show the pairing page ----
  async authorize(client: OAuthClientInformationFull, params: AuthorizationParams, res: Response): Promise<void> {
    this.assertResource(params.resource);
    const req: PairReqClaims = {
      typ: 'pairreq', cid: client.client_id, ru: params.redirectUri, cc: params.codeChallenge,
      st: params.state, sc: [SCOPE], exp: nowSec() + 600,
    };
    res.status(200).type('html').setHeader('Cache-Control', 'no-store');
    res.setHeader('Content-Security-Policy', "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'");
    res.send(this.renderPairPage(this.signer.sign('pairreq', req as unknown as Record<string, unknown>), client, params.redirectUri));
  }

  renderPairPage(signedReq: string, client: { client_name?: string }, redirectUri: string, error?: string): string {
    const host = new URL(redirectUri).host;
    return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>DroidPilot · Pair device</title>
<style>
:root{color-scheme:dark}body{margin:0;font:16px/1.5 system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:#0d1117;color:#e6edf3;display:grid;place-items:center;min-height:100vh}
main{width:min(420px,92vw);background:#161b22;border:1px solid #30363d;border-radius:14px;padding:28px}
h1{font-size:20px;margin:0 0 4px}p{color:#9da7b3;margin:8px 0}code{background:#0d1117;padding:2px 6px;border-radius:6px;color:#7ee787}
label{display:block;margin-top:18px;font-size:13px;color:#9da7b3}
input{width:100%;box-sizing:border-box;margin-top:6px;padding:14px;font:600 22px ui-monospace,SFMono-Regular,Menlo,monospace;letter-spacing:4px;text-transform:uppercase;text-align:center;background:#0d1117;color:#e6edf3;border:1px solid #30363d;border-radius:10px}
button{margin-top:18px;width:100%;padding:13px;border:0;border-radius:10px;background:#2f81f7;color:#fff;font-weight:600;font-size:16px}
.err{background:#3d1d20;border:1px solid #f85149;color:#ffb3ad;padding:10px;border-radius:8px;margin-top:12px}
.meta{font-size:13px;margin-top:16px;border-top:1px solid #30363d;padding-top:12px}
</style></head><body><main>
<h1>Pair your phone</h1>
<p><b>${escapeHtml(client.client_name ?? 'An MCP client')}</b> wants to control your Android device through DroidPilot.</p>
<p>On the phone: open <b>DroidPilot → Connection → Pair with Claude</b> and type the 8-character code shown there.</p>
${error ? `<div class="err">${escapeHtml(error)}</div>` : ''}
<form method="post" action="/oauth/pair" autocomplete="off">
<input type="hidden" name="req" value="${escapeHtml(signedReq)}">
<label for="code">Pairing code</label>
<input id="code" name="code" inputmode="text" maxlength="9" placeholder="XXXX-XXXX" required autofocus>
<button type="submit">Authorize</button>
</form>
<p class="meta">After approval you will be returned to <code>${escapeHtml(host)}</code>. Codes expire after ${Math.round(this.cfg.pairingCodeTtlSec / 60)} minutes and work once.</p>
</main></body></html>`;
  }

  decodePairRequest(signed: string): PairReqClaims | null {
    const p = this.signer.verify<PairReqClaims & Record<string, unknown>>('pairreq', signed);
    return p && p.typ === 'pairreq' ? p : null;
  }

  /** Called after a valid pairing code: returns the redirect URL carrying the authorization code. */
  completePairing(req: PairReqClaims, deviceId: string): string {
    const d = this.store.getDevice(deviceId);
    if (!d || d.revoked) throw new InvalidGrantError('Device not available');
    const code: CodeClaims = {
      typ: 'code', cid: req.cid, ru: req.ru, cc: req.cc, dev: deviceId, ov: d.oauthVersion,
      sc: req.sc, jti: randomId(), exp: nowSec() + 120,
    };
    const url = new URL(req.ru);
    url.searchParams.set('code', this.signer.sign('code', code as unknown as Record<string, unknown>));
    if (req.st !== undefined) url.searchParams.set('state', req.st);
    this.store.audit({ deviceId, kind: 'oauth.authorized', detail: { redirect_host: url.host } });
    return url.href;
  }

  private decodeCode(client: OAuthClientInformationFull, code: string): CodeClaims {
    const c = this.signer.verify<CodeClaims & Record<string, unknown>>('code', code);
    if (!c || c.typ !== 'code' || c.cid !== client.client_id) throw new InvalidGrantError('Invalid or expired authorization code');
    return c;
  }

  async challengeForAuthorizationCode(client: OAuthClientInformationFull, authorizationCode: string): Promise<string> {
    return this.decodeCode(client, authorizationCode).cc;
  }

  async exchangeAuthorizationCode(client: OAuthClientInformationFull, authorizationCode: string, _verifier?: string, redirectUri?: string, resource?: URL): Promise<OAuthTokens> {
    const c = this.decodeCode(client, authorizationCode);
    if (redirectUri !== undefined && redirectUri !== c.ru) throw new InvalidGrantError('redirect_uri mismatch');
    this.assertResource(resource);
    if (!this.usedCodes.consume(c.jti, c.exp)) throw new InvalidGrantError('Authorization code already used');
    this.assertDeviceGrant(c.dev, c.ov);
    return this.issueTokens(client.client_id, c.dev, c.ov, c.sc);
  }

  async exchangeRefreshToken(client: OAuthClientInformationFull, refreshToken: string, _scopes?: string[], resource?: URL): Promise<OAuthTokens> {
    const r = this.signer.verify<RefreshClaims & Record<string, unknown>>('refresh', refreshToken);
    if (!r || r.typ !== 'rt' || r.cid !== client.client_id) throw new InvalidGrantError('Invalid or expired refresh token');
    this.assertResource(resource);
    this.assertDeviceGrant(r.dev, r.ov);
    // Grace window: Claude may refresh proactively and on a 401 at nearly the same time.
    if (this.usedRefresh.consumeWithGrace(r.jti, r.exp, REFRESH_GRACE_MS) === 'reused') {
      // Refresh token reuse: assume theft, revoke every grant for this device.
      const d = this.store.getDevice(r.dev);
      if (d) { d.oauthVersion += 1; this.store.putDevice(d); }
      this.store.audit({ deviceId: r.dev, kind: 'oauth.refresh_reuse_detected', detail: {} });
      throw new InvalidGrantError('Refresh token already used; all sessions for this device were revoked');
    }
    return this.issueTokens(client.client_id, r.dev, r.ov, r.sc);
  }

  private issueTokens(cid: string, dev: string, ov: number, sc: string[]): OAuthTokens {
    const at: AccessClaims = { typ: 'at', cid, dev, ov, sc, exp: nowSec() + this.cfg.accessTokenTtlSec };
    const rt: RefreshClaims = { typ: 'rt', cid, dev, ov, sc, jti: randomId(), exp: nowSec() + this.cfg.refreshTokenTtlSec };
    return {
      access_token: this.signer.sign('access', at as unknown as Record<string, unknown>),
      token_type: 'bearer',
      expires_in: this.cfg.accessTokenTtlSec,
      refresh_token: this.signer.sign('refresh', rt as unknown as Record<string, unknown>),
      scope: sc.join(' '),
    };
  }

  private assertDeviceGrant(deviceId: string, ov: number): void {
    let d = this.store.getDevice(deviceId);
    if (!d) {
      // State lost (ephemeral disk): accept a correctly signed grant and restore a minimal record.
      d = { id: deviceId, name: 'Android device', createdAt: Date.now(), tokenVersion: 0, oauthVersion: ov, revoked: false };
      this.store.putDevice(d);
    }
    if (d.revoked) throw new InvalidGrantError('Device has been revoked');
    if (d.oauthVersion !== ov) throw new InvalidGrantError('Grant was revoked from the device');
  }

  private assertResource(resource?: URL): void {
    if (!resource) return;
    if (resource.origin !== this.resourceUrl.origin) throw new InvalidTargetError(`Unknown resource ${resource.href}`);
  }

  async verifyAccessToken(token: string): Promise<AuthInfo> {
    const a = this.signer.verify<AccessClaims & Record<string, unknown>>('access', token);
    if (!a || a.typ !== 'at') throw new InvalidTokenError('Invalid or expired access token');
    const d = this.store.getDevice(a.dev);
    if (d && (d.revoked || d.oauthVersion !== a.ov)) throw new InvalidTokenError('Access was revoked from the device');
    return { token, clientId: a.cid, scopes: a.sc, expiresAt: a.exp, resource: this.resourceUrl, extra: { deviceId: a.dev } };
  }

  async revokeToken(_client: OAuthClientInformationFull, request: OAuthTokenRevocationRequest): Promise<void> {
    const r = this.signer.verify<RefreshClaims & Record<string, unknown>>('refresh', request.token);
    if (r?.typ === 'rt') this.usedRefresh.consume(r.jti, r.exp);
  }
}
