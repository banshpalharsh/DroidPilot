# Connecting the official Claude app

Claude connects to remote MCP servers from Anthropic's cloud, not from your phone. That is why DroidPilot uses a public relay and the phone only makes an outbound connection.

## Prerequisites

- Relay deployed and `/healthz` answering (INSTALLATION.md §1).
- DroidPilot installed, registered, agent **Online** (INSTALLATION.md §3).
- Any Claude plan. Free plans can add one custom connector.

## 1. Add the connector

Adding connectors is easiest on claude.ai in a browser, including the phone's browser. Once added, a connector is available in the Claude Android app too.

1. claude.ai → **Settings → Connectors → Add custom connector**.
2. Name: `DroidPilot`. URL: exactly `https://<your-service>.onrender.com/mcp`, with no trailing slash. The URL must match the relay's `resource` value character for character.
3. **Advanced settings / OAuth client**: leave it on the default or choose **Register automatically**. The relay supports Dynamic Client Registration. It does not advertise Client ID Metadata Documents, so Claude falls back to DCR. No client ID or secret is needed.
4. **Add**, then **Connect**.

## 2. Pair (the authorization page)

Claude opens the relay's **Pair your phone** page.

1. On the phone, open **DroidPilot → Connect → Pair with Claude → Generate pairing code**. You get a code like `K7QM-3XRA`, valid for 5 minutes and usable once.
2. Type it into the page (lowercase and the dash are optional) → **Authorize**.
3. You are redirected back to Claude and the connector shows as connected.

What happened: Claude registered itself (DCR) → `/authorize` with PKCE S256 → you proved you hold the phone with the pairing code → the relay issued a one-hour access token and a rotating refresh token bound to this phone (`device` scope).

## 3. Enable tools and try it

In a chat, open the tools menu (the sliders icon) and make sure DroidPilot is enabled. Claude asks before each tool call unless you choose "Allow always". Keep confirmations on for write actions, at least at first.

Prompts to start with:

```
Use DroidPilot: check device_status, then take a screen snapshot and describe what's on my screen.
```
```
Open https://example.com in the DroidPilot browser, read the console and network requests, and tell me about any errors.
```
```
Open Settings on my phone, find the Battery page and tell me the current battery percentage. Don't change anything.
```
```
In the DroidPilot browser, go to https://news.ycombinator.com, run JavaScript to collect the top 5 titles and links, and show them in a table.
```

The request from the original brief, adapted to what Android allows:

```
Open https://example.com in the DroidPilot browser (not Chrome), inspect the DOM, check the JavaScript console and network requests with DroidPilot and Eruda, and tell me what errors you find.
```

Chrome's own DevTools aren't reachable without root or ADB. Ask for "the DroidPilot browser" and Claude uses `browser_open`; `open_url` only hands a link to Chrome.

## Manage access

| Action | Where |
|---|---|
| Stop everything immediately | DroidPilot → Stop agent, or the notification's **Stop agent** |
| Keep connected but refuse all commands | Settings → Action policy → Pause agent |
| Sign Claude out of this phone | Connect → **Revoke all Claude sessions** (then reconnect in Claude to pair again) |
| Remove the phone from the relay | Connect → **Unregister this device** |
| Sign out every phone and session | Change `RELAY_SECRET` on Render and redeploy |
| Remove the connector | claude.ai → Settings → Connectors → DroidPilot → Remove |

## Verify from a terminal (optional)

Use the MCP Inspector against the deployed relay. It performs the same OAuth and pairing flow in your browser:

```bash
npx @modelcontextprotocol/inspector
# Transport: Streamable HTTP · URL: https://<your-service>.onrender.com/mcp · Connect → complete pairing → Tools → List
```

`localhost` and `127.0.0.1` redirect URIs are allowed (port-agnostic) for this purpose. Restrict them with `ALLOWED_REDIRECT_HOSTS=claude.ai,claude.com` if you don't need them.
