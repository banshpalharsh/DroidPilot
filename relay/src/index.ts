import { loadConfig } from './config.js';
import { createRelay } from './server.js';

const cfg = loadConfig();
const relay = createRelay(cfg);
relay.server.listen(cfg.port, () => {
  console.log(JSON.stringify({ level: 'info', msg: 'DroidPilot relay listening', port: cfg.port, public_url: cfg.publicUrl.href, mcp_url: relay.provider.resourceUrl.href }));
});

for (const sig of ['SIGTERM', 'SIGINT'] as const) {
  process.on(sig, () => {
    console.log(JSON.stringify({ level: 'info', msg: `received ${sig}, shutting down` }));
    void relay.close().finally(() => process.exit(0));
    setTimeout(() => process.exit(0), 5000).unref();
  });
}
