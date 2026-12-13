import crypto from 'node:crypto';

function required(name: string, fallback?: string): string {
  const v = process.env[name] ?? fallback;
  if (!v) throw new Error(`Missing required environment variable ${name}`);
  return v;
}

export interface RelayConfig {
  port: number;
  publicUrl: URL;
  /** HMAC key for every token the relay issues. Rotating it revokes everything. */
  secret: Buffer;
  /** Shared key typed into the phone once, so strangers cannot register devices on your relay. */
  setupKey: string;
  stateFile: string;
  allowedRedirectHosts: string[];
  accessTokenTtlSec: number;
  refreshTokenTtlSec: number;
  pairingCodeTtlSec: number;
  defaultToolTimeoutMs: number;
  confirmToolTimeoutMs: number;
  maxResultBytes: number;
  version: string;
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): RelayConfig {
  const publicUrl = env.PUBLIC_URL ?? env.RENDER_EXTERNAL_URL ?? `http://localhost:${env.PORT ?? 8787}`;
  const secretHex = required('RELAY_SECRET', env.RELAY_SECRET);
  if (secretHex.length < 32) throw new Error('RELAY_SECRET must be at least 32 characters (use: openssl rand -hex 32)');
  const setupKey = required('RELAY_SETUP_KEY', env.RELAY_SETUP_KEY);
  if (setupKey.length < 12) throw new Error('RELAY_SETUP_KEY must be at least 12 characters');
  return {
    port: Number(env.PORT ?? 8787),
    publicUrl: new URL(publicUrl.replace(/\/+$/, '') + '/'),
    secret: crypto.createHash('sha256').update(secretHex).digest(),
    setupKey,
    stateFile: env.STATE_FILE ?? './data/state.json',
    allowedRedirectHosts: (env.ALLOWED_REDIRECT_HOSTS ?? 'claude.ai,claude.com,localhost,127.0.0.1')
      .split(',').map(s => s.trim().toLowerCase()).filter(Boolean),
    accessTokenTtlSec: Number(env.ACCESS_TOKEN_TTL_SEC ?? 3600),
    refreshTokenTtlSec: Number(env.REFRESH_TOKEN_TTL_SEC ?? 30 * 24 * 3600),
    pairingCodeTtlSec: Number(env.PAIRING_CODE_TTL_SEC ?? 300),
    defaultToolTimeoutMs: Number(env.TOOL_TIMEOUT_MS ?? 30_000),
    confirmToolTimeoutMs: Number(env.CONFIRM_TOOL_TIMEOUT_MS ?? 90_000),
    maxResultBytes: Number(env.MAX_RESULT_BYTES ?? 6 * 1024 * 1024),
    version: '0.1.0',
  };
}
