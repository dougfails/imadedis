#!/bin/sh
# IMadeDis's Wi-Fi on BaseOS: wpa_supplicant on wlan0 with a config file, and a DHCP lease
# while connected (wpa_cli calls this script back as the link comes and goes).
#   wifi.sh up CONF | down | wlan0 CONNECTED|DISCONNECTED
set -u
CTRL=/var/run/wpa_supplicant
WATCH=/run/imadedis-wifi-watch.pid
LEASE=/run/imadedis-wifi-lease.pid
stop() { [ -f "$1" ] && kill "$(cat "$1")" 2>/dev/null; rm -f "$1"; }
case "${1:-} ${2:-}" in
"up "*)
	conf="$2"
	i=0; while [ ! -d /sys/class/net/wlan0 ] && [ $i -lt 40 ]; do sleep 0.25; i=$((i + 1)); done
	[ -d /sys/class/net/wlan0 ] || exit 1
	rfkill unblock wifi 2>/dev/null; ip link set wlan0 up 2>/dev/null
	iw dev wlan0 set power_save off 2>/dev/null
	mkdir -p "$CTRL" "$(dirname "$conf")"
	[ -s "$conf" ] || printf 'ctrl_interface=%s\nupdate_config=1\n' "$CTRL" > "$conf"
	if ! wpa_cli -p "$CTRL" -i wlan0 ping 2>/dev/null | grep -q PONG; then
		rm -f "$CTRL/wlan0"
		wpa_supplicant -B -i wlan0 -c "$conf" -Dnl80211 >/dev/null 2>&1 || exit 1
	fi
	i=0; while [ ! -e "$CTRL/wlan0" ] && [ $i -lt 20 ]; do sleep 0.25; i=$((i + 1)); done
	# a lease now if already connected, and on every later connect
	wpa_cli -p "$CTRL" -i wlan0 status 2>/dev/null | grep -q "wpa_state=COMPLETED" && ! pidof udhcpc >/dev/null && udhcpc -i wlan0 -b -p "$LEASE" >/dev/null 2>&1
	stop "$WATCH"
	wpa_cli -p "$CTRL" -i wlan0 -B -P "$WATCH" -a "$0" >/dev/null 2>&1
	;;
"down "*)
	stop "$WATCH"; stop "$LEASE"
	wpa_cli -p "$CTRL" -i wlan0 terminate >/dev/null 2>&1
	ip addr flush dev wlan0 2>/dev/null; ip link set wlan0 down 2>/dev/null; rfkill block wifi 2>/dev/null
	;;
"wlan0 CONNECTED") stop "$LEASE"; udhcpc -i wlan0 -b -p "$LEASE" >/dev/null 2>&1 ;;
"wlan0 DISCONNECTED") stop "$LEASE"; ip addr flush dev wlan0 2>/dev/null ;;
*) echo "usage: wifi.sh up CONF | down" >&2; exit 2 ;;
esac
