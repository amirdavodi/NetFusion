#!/usr/bin/env bash
# NetFusion: set up your own VPN server (Xray, VLESS + Reality) in one step, then print a link for the app.
#   curl -fsSL https://raw.githubusercontent.com/amirdavodi/NetFusion/main/server/install.sh | sudo bash
# It also prepares a Cloudflare CDN way in (WebSocket + TLS on ports 8443, 2053, 2083, 2087, 2096) for the app's CDN mode.
# Needs: a Linux server you control (Ubuntu or Debian), run as root. It changes nothing else on the server.
# Options (environment variables): PORT (default 443), SNI (default www.microsoft.com: any big site with TLS 1.3).
# Safe to run again: it keeps the same keys and prints the same link.
set -euo pipefail
# No terminal may be attached (the app runs this over SSH): never stop to ask a question.
export DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=a

[ "$(id -u)" = 0 ] || { echo "Run this as root (put sudo before bash)."; exit 1; }
PORT="${PORT:-443}"
SNI="${SNI:-www.microsoft.com}"
DIR=/usr/local/etc/xray
CFG="$DIR/config.json"
ENVFILE="$DIR/netfusion-server.env"

case "$PORT" in ''|*[!0-9]*) echo "PORT must be a number."; exit 1;; esac
[ "$PORT" -ge 1 ] && [ "$PORT" -le 65535 ] || { echo "PORT must be between 1 and 65535."; exit 1; }
# Xray's official installer needs unzip, curl and openssl. Install what is missing (the package list may be stale).
NEED=""
for tool in curl unzip openssl; do command -v "$tool" >/dev/null 2>&1 || NEED="$NEED $tool"; done
if [ -n "$NEED" ]; then
  echo "Installing:$NEED"
  if command -v apt-get >/dev/null 2>&1; then
    apt-get update -y >/dev/null 2>&1 || true
    # shellcheck disable=SC2086
    apt-get install -y $NEED || { echo "Could not install:$NEED. Run: apt-get update && apt-get install -y$NEED"; exit 1; }
  else
    echo "Install these first, then run this again:$NEED"; exit 1
  fi
fi

# The port may already be used by another program (a web server, an old VPN). Name it instead of failing later.
if command -v ss >/dev/null 2>&1; then
  LISTENER="$(ss -ltnp 2>/dev/null | awk -v p=":$PORT" '$4 ~ p"$"' | head -n1 || true)"
  if [ -n "$LISTENER" ] && ! printf '%s' "$LISTENER" | grep -q '"xray"'; then
    echo "Port $PORT is already used by another program:"
    echo "  $LISTENER"
    echo "Stop that program, or run this again with a free port, for example:"
    echo "  curl -fsSL https://raw.githubusercontent.com/amirdavodi/NetFusion/main/server/install.sh | sudo PORT=8443 bash"
    exit 1
  fi
fi

if ! command -v xray >/dev/null 2>&1 && [ ! -x /usr/local/bin/xray ]; then
  echo "Installing Xray with its official installer..."
  # NF_XRAY_ZIP (CI only): a pre-downloaded Xray zip, so the installer does not need GitHub's rate-limited API.
  if [ -n "${NF_XRAY_ZIP:-}" ]; then
    bash -c "$(curl -fsSL https://github.com/XTLS/Xray-install/raw/main/install-release.sh)" @ install -l "$NF_XRAY_ZIP"
  else
    bash -c "$(curl -fsSL https://github.com/XTLS/Xray-install/raw/main/install-release.sh)" @ install
  fi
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

# The Cloudflare CDN way in (used when the app puts a Cloudflare domain in front of this server): VLESS over WebSocket and
# TLS on the HTTPS ports Cloudflare proxies. Cloudflare in "Full" mode accepts this self-signed certificate. The path is
# derived from the UUID, exactly as the app derives it, so the app needs nothing else from the server.
CDN_PORTS="8443,2053,2083,2087,2096"
WSPATH="/nf$(printf 'nf-cdn:%s' "$UUID" | sha256sum | cut -c1-16)"
if [ ! -f "$DIR/nf-cdn.key" ] || [ ! -f "$DIR/nf-cdn.crt" ]; then
  openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 3650 \
    -keyout "$DIR/nf-cdn.key" -out "$DIR/nf-cdn.crt" -subj "/CN=netfusion-origin" >/dev/null 2>&1 \
    || { echo "Could not create the certificate for the CDN port."; exit 1; }
fi
chmod 644 "$DIR/nf-cdn.key" "$DIR/nf-cdn.crt" # Xray runs as an unprivileged user and must read them

# Optional: a real certificate (Let's Encrypt) for the CDN host name instead of the self-signed one. It works while Cloudflare's
# proxy is on, because Cloudflare passes the validation request on port 80 to this server. If anything fails the self-signed
# certificate stays (Cloudflare "Full" accepts it).
if [ -n "${NF_CDN_HOST:-}" ]; then
  echo "Getting a real TLS certificate for $NF_CDN_HOST ..."
  command -v certbot >/dev/null 2>&1 || apt-get install -y certbot >/dev/null 2>&1 || true
  if command -v ufw >/dev/null 2>&1 && ufw status 2>/dev/null | grep -q "Status: active"; then ufw allow 80/tcp >/dev/null || true; fi
  if command -v certbot >/dev/null 2>&1 && certbot certonly --standalone --preferred-challenges http -d "$NF_CDN_HOST" \
       --non-interactive --agree-tos --register-unsafely-without-email --keep-until-expiring \
       --deploy-hook "cp \"\$RENEWED_LINEAGE/fullchain.pem\" $DIR/nf-cdn.crt && cp \"\$RENEWED_LINEAGE/privkey.pem\" $DIR/nf-cdn.key && chmod 644 $DIR/nf-cdn.crt $DIR/nf-cdn.key && systemctl restart xray" >/tmp/netfusion-certbot.log 2>&1 \
     && [ -f "/etc/letsencrypt/live/$NF_CDN_HOST/fullchain.pem" ]; then
    cp "/etc/letsencrypt/live/$NF_CDN_HOST/fullchain.pem" "$DIR/nf-cdn.crt"
    cp "/etc/letsencrypt/live/$NF_CDN_HOST/privkey.pem" "$DIR/nf-cdn.key"
    chmod 644 "$DIR/nf-cdn.crt" "$DIR/nf-cdn.key"
    echo "TLS certificate for $NF_CDN_HOST installed (Let's Encrypt, renews by itself)."
  else
    echo "Could not get a certificate for $NF_CDN_HOST (the self-signed one stays): $(tail -n 3 /tmp/netfusion-certbot.log 2>/dev/null | tr '\n' ' ' | cut -c1-300)"
  fi
fi

[ -f "$CFG" ] && ! grep -q netfusion-server "$CFG" && cp "$CFG" "$CFG.before-netfusion"
cat > "$CFG" <<JSON
{
  "_comment": "netfusion-server",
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
  }, {
    "listen": "0.0.0.0",
    "port": "$CDN_PORTS",
    "protocol": "vless",
    "settings": { "clients": [{ "id": "$UUID" }], "decryption": "none" },
    "streamSettings": {
      "network": "ws",
      "security": "tls",
      "tlsSettings": { "alpn": ["http/1.1"], "certificates": [{ "certificateFile": "$DIR/nf-cdn.crt", "keyFile": "$DIR/nf-cdn.key" }] },
      "wsSettings": { "path": "$WSPATH" }
    },
    "sniffing": { "enabled": true, "destOverride": ["http", "tls", "quic"] }
  }],
  "outbounds": [{ "protocol": "freedom", "tag": "direct" }]
}
JSON
chmod 644 "$CFG"

"$XRAY" run -test -config "$CFG" >/dev/null 2>&1 || "$XRAY" -test -config "$CFG" || { echo "Xray rejected the configuration."; exit 1; }

# Faster downloads on long, lossy routes (BBR). Optional: ignored when the kernel does not support it.
if ! sysctl net.ipv4.tcp_congestion_control 2>/dev/null | grep -q bbr; then
  { echo "net.core.default_qdisc=fq"; echo "net.ipv4.tcp_congestion_control=bbr"; } > /etc/sysctl.d/99-netfusion-bbr.conf
  sysctl --system >/dev/null 2>&1 || true
fi

systemctl enable xray >/dev/null 2>&1 || true
if ! systemctl restart xray || { sleep 2; ! systemctl is-active --quiet xray; }; then
  echo "Xray did not start. Its log says:"
  journalctl -u xray -n 15 --no-pager 2>/dev/null || true
  echo "Send these lines (not the link) to get help."
  exit 1
fi
if command -v ss >/dev/null 2>&1 && ! ss -ltn | grep -q ":$PORT "; then
  echo "Xray is running but nothing listens on port $PORT. Look at: journalctl -u xray -n 30 --no-pager"; exit 1
fi
if command -v ufw >/dev/null 2>&1 && ufw status 2>/dev/null | grep -q "Status: active"; then
  ufw allow "$PORT/tcp" >/dev/null && echo "ufw: opened $PORT/tcp"
  for p in 8443 2053 2083 2087 2096; do ufw allow "$p/tcp" >/dev/null; done && echo "ufw: opened the CDN ports ($CDN_PORTS)"
fi

IP="$(curl -4 -fsS --max-time 5 https://api.ipify.org 2>/dev/null || hostname -I | awk '{print $1}')"
LINK="vless://$UUID@$IP:$PORT?encryption=none&flow=xtls-rprx-vision&security=reality&sni=$SNI&fp=chrome&pbk=$PUB&sid=$SID&type=tcp#NetFusion-$IP"
echo
echo "Your server is running (Xray, VLESS + Reality, port $PORT)."
echo "The Cloudflare CDN way in is ready on ports $CDN_PORTS."
echo "If your hosting company has its own firewall (a web panel), open TCP port $PORT and $CDN_PORTS there too."
if [ -n "${NF_APP:-}" ]; then
  # Started by the NetFusion app over SSH: the app reads this one line and adds the server by itself.
  echo "NETFUSION_LINK=$LINK"
else
  echo
  echo "Copy this whole link, open NetFusion -> Servers -> Paste -> Add, and connect:"
  echo
  echo "$LINK"
  echo
  echo "Keep this link private: anyone who has it can use your server."
fi
