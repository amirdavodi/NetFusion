# Changelog

## 0.7.0
- New direction: the app installs a private VLESS-over-WebSocket Worker on the user's own Cloudflare account with the
  user's own API token (kept encrypted in the Android Keystore), then checks it can be reached from the phone.
- The bonding server, Reality and account code were removed; they stay in the git tag `netfusion-bonding-final`.
