#!/bin/sh
# Builds IMadeDis for BaseOS and copies it to a handheld running BaseOS over SSH, then restarts the
# frontend session (BaseOS's init starts it again). Usage: deploy-spike.sh [host]  (default rgsp.local)
# The card gets System/frontend (BaseOS runs it before any other frontend) and System/imadedis/.
# To go back to another frontend, delete System/frontend from the card.
set -eu
HOST=${1:-rgsp.local}
KEY=${KEY:-$HOME/.ssh/imadedis_rgsp}
cd "$(dirname "$0")/.."
OUT=baseos/build/spike-card
baseos/make-card.sh "$OUT"
SSH="ssh -i $KEY -o StrictHostKeyChecking=accept-new root@$HOST"
tar -C "$OUT" -cf - System | $SSH 'cd /mnt/sdcard && tar -xf - && sync'
# End the running frontend (the session execs it, so it is the session's process); init then
# respawns frontend-session, which starts System/frontend. Daemons the old frontend started
# (Wi-Fi, SSH) keep running until a reboot - after a reboot System/frontend has no Wi-Fi of its own yet.
$SSH 'rm -rf /mnt/sdcard/imadedis-spike.log /mnt/sdcard/System/imadedis-spike; rm -f /mnt/sdcard/imadedis.log; for p in $(ps | grep -E "System/(slot|frontend)" | grep -v grep | awk "{print \$1}"); do kill $p; done; true'
echo "deployed to $HOST; log: ssh root@$HOST cat /mnt/sdcard/imadedis.log"
