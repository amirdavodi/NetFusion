# NetFusion Worker mode (design, not built yet)

Goal: an Android app that sets up a personal Cloudflare Worker for its owner with the owner's own API token, then
uses it from inside the app, and finds the best route for the owner's mobile operator automatically.
Not a public proxy: every user runs and pays for (free tier) their own Worker. No shared servers.

## Parts
1. **Installer** (app -> api.cloudflare.com, user's own token, stored in Android Keystore, never sent elsewhere)
   - token scopes: Workers Scripts Edit, Workers KV Storage Edit, Account Settings Read.
   - creates KV, uploads our own Worker, sets secrets (random UUID, key), enables workers.dev, runs a live self-test,
     activates only if it passes. Update and "delete everything" buttons.
2. **Worker** (our own code, not derived from GPL projects): VLESS over WebSocket first; no logs with personal data,
   no third-party calls, signed random-token sessions, per-user quota/expiry later.
3. **Client**: Xray-core (already embedded) + whole-phone tunnel (tun2socks), subscription links managed in-app.
4. **Radar**: per-operator scan of Cloudflare IPs/ports/transports, measured with real upload+download (the 0.5.3 probe
   is the base). Results saved per operator and network type, re-scanned when the operator changes.

## Known limits (from Cloudflare docs, checked 2026-12-21)
- Worker TCP connect() cannot reach Cloudflare-owned IPs: sites behind Cloudflare need another route.
- No outbound UDP: no QUIC/voice calls.
- Free plan: 100k requests/day, 10 ms CPU per request.
- On the author's networks upload to workers.dev stalled after 1-2 s: the radar must prove a route works before use.
- Running a proxy on Workers may break Cloudflare's terms: show this to the user before install.

## Milestones (each ends with an installable APK and a measured result, no simulated data)
M1 installer + our Worker + live self-test. M2 client connection + subscriptions. M3 radar per operator. M4 tunnel for
the whole phone. M5 polish (quota, update, delete, Persian/English).
