import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import type { RelayConfig } from './config.js';
import { DeviceHub, DeviceOfflineError } from './hub.js';
import { TOOLS, type ToolDef } from './tools.js';

const INSTRUCTIONS = `DroidPilot controls one physical Android phone through its owner's DroidPilot app.
- Start with device_status if unsure the phone is online, then get_screen_snapshot or get_active_window.
- Native apps: use the accessibility tools (get_ui_tree, find_ui_elements, tap_element, type_text...). Element ids are valid until the next tree/find call.
- Web pages: use browser_open / browser_navigate (DroidPilot's embedded WebView). DOM, console, network, JS and Eruda tools only work there, never inside Chrome or other apps.
- Sensitive actions (sending, paying, deleting, installing, overwriting, password fields) wait for the owner to approve on the phone; a "denied" or "confirmation_timeout" error means do not retry without asking the user.
- Secure screens (banking apps, password prompts, lock screen, permission dialogs) may be blank or refuse interaction by design.`;

export function buildMcpServer(cfg: RelayConfig, hub: DeviceHub, deviceId: string): McpServer {
  const server = new McpServer(
    { name: 'droidpilot', title: 'DroidPilot', version: cfg.version },
    { capabilities: { tools: {} }, instructions: INSTRUCTIONS },
  );

  for (const t of TOOLS) {
    server.registerTool(
      t.name,
      {
        title: t.title,
        description: `[${t.category.toUpperCase()}] ${t.description}`,
        inputSchema: t.shape,
        annotations: {
          title: t.title,
          readOnlyHint: t.category === 'read',
          destructiveHint: t.category === 'destructive' || t.category === 'sensitive',
          openWorldHint: t.name.startsWith('browser_') || t.name === 'open_url',
        },
      },
      async (args: Record<string, unknown>, extra: { signal: AbortSignal }) => runTool(cfg, hub, deviceId, t, args, extra.signal),
    );
  }
  return server;
}

async function runTool(cfg: RelayConfig, hub: DeviceHub, deviceId: string, t: ToolDef, args: Record<string, unknown>, signal: AbortSignal) {
  if (t.local && t.name === 'device_status') {
    return { content: [{ type: 'text' as const, text: JSON.stringify(hub.status(deviceId), null, 2) }] };
  }
  const base = t.category === 'sensitive' || t.category === 'destructive' ? cfg.confirmToolTimeoutMs : cfg.defaultToolTimeoutMs;
  const timeout = Math.min(Math.max(base, t.timeoutMs?.(args ?? {}) ?? 0), 180_000);
  try {
    const r = await hub.call(deviceId, t.name, args ?? {}, t.category, timeout, signal);
    const content = r.content.map(c => c.type === 'image'
      ? { type: 'image' as const, data: c.data!, mimeType: c.mimeType! }
      : { type: 'text' as const, text: c.text ?? '' });
    if (!r.ok) {
      content.unshift({ type: 'text' as const, text: JSON.stringify({ error: r.error }, null, 2) });
      return { content, isError: true };
    }
    if (content.length === 0) content.push({ type: 'text' as const, text: '{"ok":true}' });
    return { content };
  } catch (e) {
    const code = e instanceof DeviceOfflineError ? 'device_offline' : 'relay_error';
    return { content: [{ type: 'text' as const, text: JSON.stringify({ error: { code, message: (e as Error).message } }) }], isError: true };
  }
}
