# Changelog

## 0.18.1
- Free servers: one bad link made the core refuse a whole batch of 40 and the app counted them as "dead". A refused batch is now halved until the bad links are alone, and the result says how many answered, how many carried a download and how many the core refused (with the first reason).

## 0.18.0
- Free servers (automatic): the app downloads public lists of free servers, tests a random sample of 240 with the real core on the network in use (a 204 request, then a real ~300 KB download, because many servers carry the tiny reply and stall), keeps the best per network and connects to the best by itself, trying the next ones if it fails. One Xray instance tests 40 servers at once, each behind its own local port.
- The servers are run by strangers: HTTPS stays private, unencrypted traffic does not; the card says so.

## 0.17.8
- CDN mode on a network where the radar measured that every Cloudflare route stalls on a real download now connects through the user's own direct server (Reality) first, instead of a green but empty CDN tunnel. Research: Cloudflare's community and reports describe carriers (IR-MCI seen at ~63-67 KB) cutting Cloudflare flows after a few tens of KB, whatever the transport.

## 0.17.7
- Server setup can get a real Let's Encrypt certificate for the CDN host name (HTTP-01 through Cloudflare's proxy, auto-renewing); the CDN screen has a card for it. If issuing fails, the self-signed certificate stays.

## 0.17.6
- The CDN radar now measures what matters. Field test: every route carried the tiny 204 reply and then stalled after ~80 KB (also with random names), so the old ranking picked routes that cannot carry traffic. Step 3 downloads ~300 KB through the 30 best routes; routes that deliver it come first (fastest first), stalling routes are marked, and if none delivers, the app says so instead of showing a green "connected".

## 0.17.5
- CDN screen: "Test real download and random names" runs a ~400 KB download through the best saved routes and through random names under the domain (adds a proxied wildcard DNS record with the user's token if missing), and reports bytes and time per route. Shows whether a route only carries tiny replies.

## 0.17.4
- New "Full diagnosis" button (home, when connected): name lookups, raw-IP requests, 8 parallel connections, a page, a 1 MB download and the core's error lines, each with real timings, so a screenshot shows where the chain breaks.
- CDN mode keeps the Xray core log at "info" (local file, overwritten at every start) so errors are visible.
- Settings switch for Mux in CDN mode, to compare with and without it.

## 0.17.3
- CDN mode no longer fragments the TLS hello (it made the route fail to connect; reports say Iran's DPI reassembles fragments).
- CDN mode multiplexes connections over one WebSocket (mux) so a fresh connection no longer pays a full TLS+WebSocket handshake through the CDN. A real-client CI test sends 12 parallel requests through it.

## 0.17.2
- Fix: the newest Xray (26.x, which every build embeds) removed the old `vnext` VLESS format and `headers.Host`. The app now writes the flat format, so every mode (Reality, CDN) loads in the current core.
- A real Xray client is run in CI with the config the app generates against the real server (all CDN ports, with and without TLS fragments).

## 0.7.0
- New direction: the app installs a private VLESS-over-WebSocket Worker on the user's own Cloudflare account with the
  user's own API token (kept encrypted in the Android Keystore), then checks it can be reached from the phone.
- The bonding server, Reality and account code were removed; they stay in the git branch `bonding-final`.

## 0.10.0
- Worker v2: private subscription address `/sub/<token>` (base64 VLESS links, profile title with a usage snapshot).
- App: Subscription card (copy address, publish the radar's fastest routes, daily request usage from Cloudflare analytics).

## 0.10.1
- VPN card: "Test blocked sites" makes a real HTTPS request to 10 common sites through the VPN and shows the result or the exact error.

## 0.11.0
- FakeDNS: lookups no longer cost a Worker connection; names are resolved by the Worker (poisoned local DNS cannot matter).
- Worker v3: replies at once and queues the first bytes (one round trip less per connection).

## 0.12.0
- Radar measures ping on every route and ranks by speed and ping together; the list shows both.
- The VPN uses the best saved route for the network the phone is on right now (Wi-Fi or this SIM's operator).
- Subscription entries carry the measured ping in their names.

## 0.12.1
- Subscription is never empty: before any routes are published it offers the Worker's own address.
- Subscription card: button to create a new subscription address (the old one stops working).

## 0.13.0
- New home screen: one big connect button, route chosen automatically for the network in use.
- Bottom tabs: Home, Routes (Worker, subscription, radar), Settings.
- Settings: auto-connect, TLS fragment, custom DNS (validated), split tunneling (bypass or only selected apps), link to the system kill switch.

## 0.14.0
- Worker v4: WebSocket early data (first bytes ride in the upgrade request). Used only after the Worker was updated from the app.
- TLS fragments are sent 1-2 ms apart instead of 10-20 ms.
- Home: speed test (new-connection time and download speed through the VPN).

## 0.15.0
- Own-server mode: add a vless:// link (Reality, TLS, WebSocket, gRPC) or a subscription; no Cloudflare needed.
- server/install.sh: one command sets up Xray with Reality on your server and prints the link.
- The Cloudflare Worker tools moved behind "Servers -> Worker (advanced)" with a warning about Cloudflare's rules.

## 0.16.0
- Servers: "Set up your server automatically". Enter the IP, user name and password; the app logs in over SSH, installs Xray with Reality and adds the server itself.
- The password is used for that one login only (never saved, never on a command line). The server's SSH key must be confirmed once, is remembered, and a changed key stops the login.
- server/install.sh prints one machine-readable line when the app runs it, and never waits for a question.
- Tests: SSH host-key, wrong-password, sudo and link hand-over are tested against a real OpenSSH server in CI.

## 0.17.0
- Cloudflare CDN mode: the server (server/install.sh) also listens on the five HTTPS ports Cloudflare proxies (WebSocket + TLS, self-signed certificate for Cloudflare "Full"); the app puts it behind the user's own domain through Cloudflare's API.
- Servers -> Cloudflare CDN: token (the Cloudflare page opens with the 3 permissions ticked), domain (asked only when there are several, with the best choice and why), server, one button. Zone SSL mode is changed to Full only after the user agrees, and every change is read back.
- CDN radar: about 150 Cloudflare addresses from the official ranges are measured on the network in use (Wi-Fi or this operator) with a real request through the tunnel, then the best 12 on all five ports; the best 20 are kept per network.
- Connecting in CDN mode uses the best route and moves to the next one by itself if it fails the end-to-end check. The first connection on a new network measures it automatically.
- Tests: the real installer and a real Xray are run in CI and the app's tunnel probe is checked against all five CDN ports.

## 0.17.1
- CDN mode: the VPN's TLS now offers only HTTP/1.1 (alpn). Without it Cloudflare can pick HTTP/2, where a WebSocket cannot be upgraded; the radar already forced HTTP/1.1, which is why it measured working routes while the VPN did not connect.
- When a connection fails, the message now lists the reason for every route that was tried, not only the last one.
