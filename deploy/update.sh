#!/bin/sh
# Updates the NetFusion server binary. Keeps your data, port and accounts. Run as root.
# Do not run install.sh again for updates: it resets the port.
set -eu
[ "$(id -u)" = 0 ] || { echo "Run as root: sudo sh update.sh"; exit 1; }
case "$(uname -m)" in
  x86_64) ARCH=amd64 ;;
  aarch64) ARCH=arm64 ;;
  *) echo "Unsupported CPU"; exit 1 ;;
esac
curl -fL "https://github.com/amirdavodi/NetFusion/releases/latest/download/netfusion-server-linux-$ARCH" -o /usr/local/bin/netfusion-server.new
chmod 755 /usr/local/bin/netfusion-server.new
mv /usr/local/bin/netfusion-server.new /usr/local/bin/netfusion-server
systemctl restart netfusion
sleep 2
systemctl is-active netfusion
