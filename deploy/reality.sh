#!/usr/bin/env bash
# NetFusion: add a VLESS + Reality entrance to this server, for networks that reset or throttle ordinary connections.
# It runs Xray on its own port (default 8443) next to the NetFusion server; nothing of the NetFusion server is changed.
#   curl -fL https://raw.githubusercontent.com/amirdavodi/NetFusion/main/deploy/reality.sh | sudo bash
# Options (environment): REALITY_PORT (default 8443), REALITY_SNI (default www.microsoft.com; any big TLS 1.3 site)
# Safe to run again: it keeps the keys and prints the link again.
set -euo pipefail

[ "$(id -u)" = 0 ] || { echo "Run this as root (put sudo before bash)."; exit 1; }
PORT="${REALITY_PORT:-8443}"
SNI="${REALITY_SNI:-www.microsoft.com}"
DIR=/usr/local/etc/xray
CFG="$DIR/config.json"
ENVFILE="$DIR/netfusion-reality.env"

if ! command -v xray >/dev/null 2>&1 && [ ! -x /usr/local/bin/xray ]; then
  echo "Installing Xray with its official installer..."
  bash -c "$(curl -fsSL https://github.com/XTLS/Xray-install/raw/main/install-release.sh)" @ install
fi
XRAY="$(command -v xray || echo /usr/local/bin/xray)"
[ -x "$XRAY" ] || { echo "Xray was not installed. Install it by hand, then run this again."; exit 1; }
mkdir -p "$DIR"

if [ ! -f "$ENVFILE" ]; then
  UUID="$(cat /proc/sys/kernel/random/uuid)"
  SID="$(openssl rand -hex 8)"
  KEYS="$("$XRAY" x25519)"
  # Older Xray prints "Private key / Public key", newer "PrivateKey / Password": line 1 is private, line 2 is public.
  PRIV="$(printf '%s\n' "$KEYS" | sed -n '1p' | awk '{print $NF}')"
  PUB="$(printf '%s\n' "$KEYS" | sed -n '2p' | awk '{print $NF}')"
  if [ "${#PRIV}" -ne 43 ] || [ "${#PUB}" -ne 43 ]; then
    echo "Could not read the keys from 'xray x25519'. Its output was:"; printf '%s\n' "$KEYS"; exit 1
  fi
  umask 077
  cat > "$ENVFILE" <<ENV
UUID=$UUID
SID=$SID
PRIV=$PRIV
PUB=$PUB
PORT=$PORT
SNI=$SNI
ENV
fi
# shellcheck disable=SC1090
. "$ENVFILE"

[ -f "$CFG" ] && ! grep -q netfusion-reality "$CFG" && cp "$CFG" "$CFG.before-netfusion"
cat > "$CFG" <<JSON
{
  "_comment": "netfusion-reality",
  "log": { "loglevel": "warning" },
  "inbounds": [{
    "listen": "0.0.0.0",
    "port": $PORT,
    "protocol": "vless",
    "settings": { "clients": [{ "id": "$UUID", "flow": "xtls-rprx-vision" }], "decryption": "none" },
    "streamSettings": {
      "network": "tcp",
      "security": "reality",
      "realitySettings": {
        "show": false,
        "dest": "$SNI:443",
        "xver": 0,
        "serverNames": ["$SNI"],
        "privateKey": "$PRIV",
        "shortIds": ["$SID"]
      }
    },
    "sniffing": { "enabled": true, "destOverride": ["http", "tls", "quic"] }
  }],
  "outbounds": [{ "protocol": "freedom", "tag": "direct" }]
}
JSON
chmod 644 "$CFG"

"$XRAY" run -test -config "$CFG" >/dev/null 2>&1 || "$XRAY" -test -config "$CFG" || { echo "Xray rejected the configuration."; exit 1; }
systemctl enable xray >/dev/null 2>&1 || true
systemctl restart xray
sleep 2
systemctl is-active --quiet xray || { echo "Xray did not start. Look at: journalctl -u xray -n 30 --no-pager"; exit 1; }
if command -v ss >/dev/null 2>&1 && ! ss -ltn | grep -q ":$PORT "; then
  echo "Xray is running but nothing listens on port $PORT. Look at: journalctl -u xray -n 30 --no-pager"; exit 1
fi
if command -v ufw >/dev/null 2>&1 && ufw status 2>/dev/null | grep -q "Status: active"; then
  ufw allow "$PORT/tcp" >/dev/null && echo "ufw: opened $PORT/tcp"
fi

IP="$(curl -4 -fsS --max-time 5 https://api.ipify.org 2>/dev/null || hostname -I | awk '{print $1}')"
echo
echo "Reality is running on port $PORT."
echo "If your hosting company has its own firewall (a web panel), open TCP port $PORT there too."
echo
echo "Import this link into v2rayNG (Android) or Hiddify, then test the internet through it:"
echo
echo "vless://$UUID@$IP:$PORT?encryption=none&flow=xtls-rprx-vision&security=reality&sni=$SNI&fp=chrome&pbk=$PUB&sid=$SID&type=tcp#NetFusion-Reality"
echo
echo "For the NetFusion app itself (Reality inside the app) use this server code:"
echo
NFPORT="$(sed -n 's/.*-port[ =]\([0-9]\{1,5\}\).*/\1/p' /etc/systemd/system/netfusion.service 2>/dev/null | head -n1)"
BASE=""
if command -v netfusion-server >/dev/null 2>&1; then
  BASE="$(netfusion-server -port "${NFPORT:-443}" -public "$IP" -code 2>/dev/null | sed -n 's/^SERVER CODE: //p' | head -n1)"
fi
if [ -n "$BASE" ]; then
  echo "${BASE}~$PORT/$UUID/$PUB/$SID/$SNI"
else
  echo "(could not read the NetFusion server code here; take it from the server and append: ~$PORT/$UUID/$PUB/$SID/$SNI)"
fi
echo
