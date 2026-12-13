import fs from 'node:fs';
import path from 'node:path';

export interface DeviceRecord {
  id: string;
  name: string;
  createdAt: number;
  /** Version of the device credential. Bumped on rotation. */
  tokenVersion: number;
  pendingTokenVersion?: number;
  /** Version of OAuth grants for this device. Bumped to revoke every Claude session. */
  oauthVersion: number;
  revoked: boolean;
  lastSeen?: number;
  info?: Record<string, unknown>;
}

export interface AuditEntry {
  ts: number;
  deviceId?: string;
  kind: string;
  detail: Record<string, unknown>;
}

interface StateShape {
  devices: Record<string, DeviceRecord>;
  audit: AuditEntry[];
}

const MAX_AUDIT = 500;

/**
 * Small JSON-file store. On hosts with an ephemeral disk (Render free) this file can
 * disappear on restart; signed tokens still verify, and missing device records are
 * re-created from the signed credential. Revocations only survive if the disk survives.
 */
export class Store {
  private state: StateShape = { devices: {}, audit: [] };
  private timer: NodeJS.Timeout | null = null;

  constructor(private readonly file: string) {
    try {
      if (fs.existsSync(file)) this.state = JSON.parse(fs.readFileSync(file, 'utf8')) as StateShape;
      this.state.devices ??= {};
      this.state.audit ??= [];
    } catch (e) {
      console.error(JSON.stringify({ level: 'warn', msg: 'state file unreadable, starting empty', error: String(e) }));
    }
  }

  getDevice(id: string): DeviceRecord | undefined {
    return this.state.devices[id];
  }

  listDevices(): DeviceRecord[] {
    return Object.values(this.state.devices);
  }

  putDevice(d: DeviceRecord): void {
    this.state.devices[d.id] = d;
    this.save();
  }

  audit(entry: Omit<AuditEntry, 'ts'>): void {
    const e = { ts: Date.now(), ...entry };
    this.state.audit.push(e);
    if (this.state.audit.length > MAX_AUDIT) this.state.audit.splice(0, this.state.audit.length - MAX_AUDIT);
    console.log(JSON.stringify({ level: 'audit', ...e }));
    this.save();
  }

  recentAudit(deviceId: string, limit = 50): AuditEntry[] {
    return this.state.audit.filter(a => a.deviceId === deviceId).slice(-limit);
  }

  private save(): void {
    if (this.timer) return;
    this.timer = setTimeout(() => {
      this.timer = null;
      try {
        fs.mkdirSync(path.dirname(this.file), { recursive: true });
        const tmp = `${this.file}.tmp`;
        fs.writeFileSync(tmp, JSON.stringify(this.state), { mode: 0o600 });
        fs.renameSync(tmp, this.file);
      } catch (e) {
        console.error(JSON.stringify({ level: 'warn', msg: 'state save failed', error: String(e) }));
      }
    }, 250);
  }

  flush(): void {
    if (this.timer) {
      clearTimeout(this.timer);
      this.timer = null;
    }
    try {
      fs.mkdirSync(path.dirname(this.file), { recursive: true });
      fs.writeFileSync(this.file, JSON.stringify(this.state), { mode: 0o600 });
    } catch { /* best effort */ }
  }
}
