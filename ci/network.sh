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
iptables -P FORWARD ACCEPT
