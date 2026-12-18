#!/bin/sh
# Starts a throwaway server on the runner and drives the app against it (10.0.2.2 = runner).
set -eu
PASS="ci$(head -c 12 /dev/urandom | od -An -tx1 | tr -d ' \n')"
sudo sh ci/network.sh
sudo env NETFUSION_PASSWORD="$PASS" ./netfusion-server -data /tmp/nfdata -create-admin boss
sudo sh -c 'nohup ./netfusion-server -data /tmp/nfdata > /tmp/nfserver.log 2>&1 &'
sleep 2
CODE=$(sudo ./netfusion-server -data /tmp/nfdata -public 10.0.2.2 -code | sed 's/^SERVER CODE: //')
python3 -I ci/smoke.py app-debug.apk "$CODE" "$PASS" || { sudo cat /tmp/nfserver.log; exit 1; }
