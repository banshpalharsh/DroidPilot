import crypto from 'node:crypto';

/**
 * Compact HMAC-SHA256 signed tokens: base64url(json) + "." + base64url(mac).
 * Stateless by design so a free host that restarts or wipes its disk does not
 * invalidate the phone's credential or Claude's OAuth session.
 */
export class TokenSigner {
  constructor(private readonly key: Buffer) {}

  private mac(data: string, purpose: string): string {
    return crypto.createHmac('sha256', this.key).update(purpose).update('\0').update(data).digest('base64url');
  }

  sign(purpose: string, payload: Record<string, unknown>): string {
    const body = Buffer.from(JSON.stringify(payload)).toString('base64url');
    return `${body}.${this.mac(body, purpose)}`;
  }

  verify<T extends Record<string, unknown>>(purpose: string, token: string | undefined | null): T | null {
    if (!token || typeof token !== 'string' || token.length > 8192) return null;
    const dot = token.lastIndexOf('.');
    if (dot <= 0) return null;
    const body = token.slice(0, dot);
    const sig = token.slice(dot + 1);
    const expected = this.mac(body, purpose);
    const a = Buffer.from(sig);
    const b = Buffer.from(expected);
    if (a.length !== b.length || !crypto.timingSafeEqual(a, b)) return null;
    try {
      const payload = JSON.parse(Buffer.from(body, 'base64url').toString('utf8')) as T & { exp?: number };
      if (typeof payload.exp === 'number' && payload.exp < Math.floor(Date.now() / 1000)) return null;
      return payload;
    } catch {
      return null;
    }
  }

  /** Deterministic secret derived from an identifier (used for stateless DCR client secrets). */
  derive(purpose: string, id: string): string {
    return this.mac(id, `derive:${purpose}`);
  }
}

export function nowSec(): number {
  return Math.floor(Date.now() / 1000);
}

export function randomId(bytes = 16): string {
  return crypto.randomBytes(bytes).toString('base64url');
}

export function safeEqual(a: string, b: string): boolean {
  const ha = crypto.createHash('sha256').update(a).digest();
  const hb = crypto.createHash('sha256').update(b).digest();
  return crypto.timingSafeEqual(ha, hb);
}

/** Single-use registry for jti values (auth codes, refresh tokens). Entries expire with their token. */
export class UsedIds {
  private readonly ids = new Map<string, { exp: number; usedAt: number }>();
  /** Returns false if the id was already used. */
  consume(id: string, expSec: number): boolean {
    return this.consumeWithGrace(id, expSec, 0) === 'fresh';
  }
  /**
   * 'fresh' on first use, 'grace' if re-used within graceMs of the first use (concurrent refresh
   * from the same client), 'reused' otherwise (treat as theft).
   */
  consumeWithGrace(id: string, expSec: number, graceMs: number): 'fresh' | 'grace' | 'reused' {
    this.gc();
    const prev = this.ids.get(id);
    if (!prev) {
      this.ids.set(id, { exp: expSec, usedAt: Date.now() });
      return 'fresh';
    }
    return graceMs > 0 && Date.now() - prev.usedAt <= graceMs ? 'grace' : 'reused';
  }
  private gc() {
    if (this.ids.size < 5000) return;
    const now = nowSec();
    for (const [k, v] of this.ids) if (v.exp < now) this.ids.delete(k);
  }
}
