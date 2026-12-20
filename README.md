# NetFusion

One Connection. Multiple Paths. Better Internet.

Android app plus a self-hosted server that uses Wi-Fi and mobile data at the same time.

## 0.4.0 Beta (adds the admin monitoring panel)

Update an existing server: `curl -fL https://raw.githubusercontent.com/amirdavodi/NetFusion/main/deploy/update.sh | sudo sh`

## 0.3.0 Beta
- Phone-wide VPN (IPv4) over every available network, AES-256-GCM
- Packet-level bonding with reordering; modes: Smart, Gaming, Download Boost, Stability
- Accounts, subscriptions with expiry and data quota, in-app admin panel
- Network monitoring, speed test, statistics, Persian and English

## Server setup (Ubuntu/Debian VPS with a public IP)
    curl -fLO https://raw.githubusercontent.com/amirdavodi/NetFusion/main/deploy/install.sh
    sudo sh install.sh
It asks for the administrator's username and password and prints a **server code**.
Open TCP and UDP port 8443 in your provider's firewall. Paste the code into the app under
Account. Administrators get the admin panel; customers create an account and you activate it.

## Limits
- Bonding helps most when both links are of similar quality; measure it, do not assume it.
- IPv6 is blocked while connected (not tunnelled).
- Payment is manual: the customer pays you, you activate the account.
- One app cannot normally use two Wi-Fi networks at once.
- Not yet security audited. Debug-signed test builds.


## Reality entrance (experimental, step 1)

For networks that reset or throttle ordinary connections to the server, `deploy/reality.sh` adds a VLESS + Reality entrance
(Xray) on its own port next to the NetFusion server; nothing of the NetFusion server changes:

    curl -fL https://raw.githubusercontent.com/amirdavodi/NetFusion/main/deploy/reality.sh | sudo bash

It prints a `vless://` link. Step 1 only proves, with an off-the-shelf client (v2rayNG, Hiddify), that Reality passes your
network. Carrying the NetFusion tunnel over it inside the app (step 2) is built only after that test succeeds.
The script was checked with stub commands, not on a real server yet.
