# Changelog
## 0.6.1
- Reality: the tunnel now targets the server's own public address instead of 127.0.0.1, because the Xray server blocks loopback targets ("blocked by a finalrule"). Found on a real server: the phone reached the Reality entrance and was accepted.

## 0.6.0
- Reality (VLESS + Reality via Xray-core) built into the app. A server code with a `~port/uuid/publicKey/shortId/serverName` part makes the app reach the server through Reality instead of the Cloudflare relay. Run `deploy/reality.sh` on the server; it prints the full code.

## Unreleased
- deploy/reality.sh: installs Xray with a VLESS + Reality entrance on its own port and prints a client link (step 1: prove it passes the network before building it into the app)
## 0.5.3
- Settings: "Find the best Cloudflare route". Some networks (found on a real phone, Wi-Fi and mobile data) drop uploads to parts of Cloudflare; the app tests a spread of Cloudflare addresses with real upload traffic to the relay Worker (/wsecho), keeps the best one per network type and uses it for sign-in and the tunnel. Results are measured, never assumed.
- relay/worker.js: /wsecho (upload test) and /httpecho routes; lighter relay loop
## 0.5.2
- Diagnosing relay tunnels that stop sending after ~2 s: the diagnostics report now lists recent tunnel events (no traffic, no credentials); discarded relay connections are cancelled instead of lingering; a stalled TLS write now fails instead of spinning
- Diagnostics report shows how many bytes the relay WebSocket has queued but not yet sent (uplink stall check)
- relay/worker.js logs per-session counters (messages, bytes, close reason) to Workers Logs
## 0.5.1
- Relay: clearer errors, diagnostics endpoint /probe/<location> on the Worker, emulator test through a stand-in relay
## 0.5.0
- TCP transport for networks that block UDP (Settings: Use TCP), server endpoint POST /tunnel
- Cloudflare relay: server code can end with @worker.host/location; the app tunnels over WebSocket through a Worker (relay/worker.js) with TLS end to end
- Server update needed (deploy/update.sh)
## 0.4.3
- Data allowance can be set in MB (0 or at least 100) as well as GB; the user list shows used / allowance. Server update needed (deploy/update.sh).
## 0.4.2
- Admin can set each subscriber's data allowance in GB (also data only, without resetting usage or dates)
## 0.4.1
- Interface polish: app icon and dark theme, edge-to-edge layout, glowing power button, area charts with grid, usage gauges, status pills
- Sign-in: paste server code, show/hide password, clearer errors
- Admin panel split into Overview / Users / Server tabs, user search and status chips
## 0.4.0
- Admin monitoring panel: CPU, RAM, disk, network charts, online users with per-path stats, logs, disconnect and restart
- deploy/update.sh
## 0.3.0
- VPN with multi-path bonding and failover, bonding server, accounts, subscriptions, admin panel
## 0.2.1
- Acceptance fixes: N/A labels, download/upload totals, diagnostics, battery, terms, coming-soon settings
- CI launch test on Android 8 and 14
## 0.2.0
- Replaced the placeholder UI with real measurements and five working screens
## 0.1.0
- UI starter
