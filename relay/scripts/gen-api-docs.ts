// Generates ../API_REFERENCE.md from src/tools.ts (the schemas Claude actually sees).
import fs from 'node:fs';
import path from 'node:path';
import { z } from 'zod';
import { TOOLS } from '../src/tools.js';

const lines: string[] = [];
lines.push('# DroidPilot MCP API reference', '');
lines.push('Generated from `relay/src/tools.ts` by `npm run docs`. Do not edit by hand.', '');
lines.push('Endpoint: `POST https://<relay>/mcp` (MCP Streamable HTTP, stateless, JSON responses). Auth: OAuth 2.1 bearer token obtained through the pairing flow (see CLAUDE_SETUP.md).', '');
lines.push('Categories: **read** (observes), **normal** (interacts), **sensitive** (on-device approval by default), **destructive** (approval always; cannot be auto-allowed). The phone may escalate a call (e.g. tapping a button labelled "Send", typing into a password field, any gesture inside a payment app or Settings) but never downgrade it.', '');
lines.push('Errors are returned as `isError: true` with a JSON text block `{"error":{"code","message"}}`. Common codes: `device_offline`, `timeout`, `cancelled`, `agent_paused`, `denied`, `confirmation_timeout`, `denied_by_policy`, `accessibility_disabled`, `screen_capture_disabled`, `element_not_found`, `stale_element`, `own_ui_blocked`, `javascript_disabled`, `not_authorized`, `result_too_large`.', '');
const groups: Array<[string, (n: string) => boolean]> = [
  ['Device', n => ['device_status', 'device_info', 'list_installed_apps', 'launch_app', 'open_url', 'get_active_window', 'get_screen_snapshot'].includes(n)],
  ['UI automation (AccessibilityService)', n => ['get_ui_tree', 'find_ui_elements', 'tap_element', 'tap_coordinates', 'long_press', 'swipe', 'scroll', 'type_text', 'press_back', 'press_home', 'wait_for_element', 'execute_ui_sequence'].includes(n)],
  ['Embedded browser', n => n.startsWith('browser_')],
  ['Eruda', n => n.startsWith('eruda_')],
  ['Screen', n => ['request_screen_capture_permission', 'capture_screen', 'get_screen_dimensions'].includes(n)],
  ['Files (Storage Access Framework)', n => ['list_accessible_files', 'read_file', 'create_file', 'write_file', 'delete_file'].includes(n)],
];
lines.push('## Index', '');
for (const [g, f] of groups) lines.push(`- **${g}**: ${TOOLS.filter(t => f(t.name)).map(t => `[\`${t.name}\`](#${t.name})`).join(', ')}`);
lines.push('');
for (const [g, f] of groups) {
  lines.push(`## ${g}`, '');
  for (const t of TOOLS.filter(t => f(t.name))) {
    lines.push(`### ${t.name}`, '');
    lines.push(`*${t.title}* · category **${t.category}**${t.local ? ' · answered by the relay (works while the phone is offline)' : ''}`, '');
    lines.push(t.description, '');
    const schema = z.toJSONSchema(z.object(t.shape)) as { properties?: Record<string, Record<string, unknown>>; required?: string[] };
    const props = Object.entries(schema.properties ?? {});
    if (props.length === 0) { lines.push('No arguments.', ''); continue; }
    lines.push('| Argument | Type | Required | Notes |', '|---|---|---|---|');
    for (const [name, p] of props) {
      const type = p.enum ? (p.enum as unknown[]).map(v => `\`${v}\``).join(' / ') : (p.type as string | undefined) ?? (p.anyOf ? 'any' : 'object');
      const bounds = [p.minimum !== undefined && Math.abs(p.minimum as number) < Number.MAX_SAFE_INTEGER ? `min ${p.minimum}` : '', p.maximum !== undefined && Math.abs(p.maximum as number) < Number.MAX_SAFE_INTEGER ? `max ${p.maximum}` : '', p.maxLength !== undefined ? `≤${p.maxLength} chars` : '', p.maxItems !== undefined ? `≤${p.maxItems} items` : ''].filter(Boolean).join(', ');
      lines.push(`| \`${name}\` | ${type} | ${schema.required?.includes(name) ? 'yes' : ''} | ${[p.description, bounds].filter(Boolean).join('. ').replace(/\|/g, '\\|')} |`);
    }
    lines.push('');
  }
}
fs.writeFileSync(path.resolve(import.meta.dirname, '../../API_REFERENCE.md'), lines.join('\n'));
console.log(`wrote API_REFERENCE.md (${TOOLS.length} tools)`);
