#!/bin/sh
# NetFusion server installer for Ubuntu/Debian (x86_64 or arm64). Run as root.
set -eu
[ "$(id -u)" = 0 ] || { echo "Run as root: sudo sh install.sh"; exit 1; }
PORT=${PORT:-8443}
case "$(uname -m)" in
  x86_64) ARCH=amd64 ;;
  aarch64) ARCH=arm64 ;;
  *) echo "Unsupported CPU"; exit 1 ;;
esac
command -v curl >/dev/null && command -v iptables >/dev/null || { apt-get update && apt-get install -y curl iptables; }

curl -fL "https://github.com/amirdavodi/NetFusion/releases/latest/download/netfusion-server-linux-$ARCH" -o /usr/local/bin/netfusion-server.new
chmod 755 /usr/local/bin/netfusion-server.new
mv /usr/local/bin/netfusion-server.new /usr/local/bin/netfusion-server

cat > /usr/local/sbin/netfusion-net <<'NET'
#!/bin/sh
set -e
OUT=$(ip route show default | awk '{print $5; exit}')
ip tuntap add dev nf0 mode tun 2>/dev/null || true
ip addr replace 10.66.0.1/16 dev nf0
ip link set nf0 up mtu 1300
sysctl -qw net.ipv4.ip_forward=1
add() { t=$1; shift; iptables -t "$t" -C "$@" 2>/dev/null || iptables -t "$t" -I "$@"; }
add nat POSTROUTING -s 10.66.0.0/16 -o "$OUT" -j MASQUERADE
add filter FORWARD -i nf0 -j ACCEPT
add filter FORWARD -o nf0 -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT
# Clients must not reach the server itself, its private networks, or send mail.
add filter INPUT -i nf0 -j DROP
add filter INPUT -i nf0 -p tcp --dport 8443 -j ACCEPT
for net in 10.0.0.0/8 172.16.0.0/12 192.168.0.0/16 169.254.0.0/16 100.64.0.0/10; do add filter FORWARD -i nf0 -d $net -j DROP; done
add filter FORWARD -i nf0 -p tcp --dport 25 -j DROP
add mangle FORWARD -p tcp --tcp-flags SYN,RST SYN -o nf0 -j TCPMSS --set-mss 1260
add mangle FORWARD -p tcp --tcp-flags SYN,RST SYN -i nf0 -j TCPMSS --set-mss 1260
NET
chmod 755 /usr/local/sbin/netfusion-net

cat > /etc/systemd/system/netfusion.service <<UNIT
[Unit]
Description=NetFusion bonding server
After=network-online.target
Wants=network-online.target
[Service]
ExecStartPre=/usr/local/sbin/netfusion-net
ExecStart=/usr/local/bin/netfusion-server -port $PORT
Restart=always
RestartSec=3
[Install]
WantedBy=multi-user.target
UNIT

printf 'Admin username [admin]: '; read -r ADMIN; ADMIN=${ADMIN:-admin}
printf 'Admin password (8+ characters): '; stty -echo; read -r PASS; stty echo; echo
systemctl stop netfusion 2>/dev/null || true
NETFUSION_PASSWORD="$PASS" netfusion-server -create-admin "$ADMIN"
systemctl daemon-reload
systemctl enable --now netfusion

if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then
  ufw allow $PORT/tcp; ufw allow $PORT/udp
fi
IP=$(curl -4fsS https://api.ipify.org || hostname -I | awk '{print $1}')
echo
echo "Installed. Paste this into the app:"
netfusion-server -port $PORT -public "$IP" -code
