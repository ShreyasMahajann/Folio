#!/system/bin/sh
# Power rules for this tablet, run by init at boot (service flash_recovery in init.rc).
# - Deep sleep on this firmware never wakes, so a kernel wake lock keeps the tablet out of it.
# - With the screen off for 2 minutes, Wi-Fi goes off (the Wi-Fi dongle is the biggest drain).
#   It comes back as soon as the screen is on.
# - On battery, with the screen off for LIMIT seconds (1 hour) and no music playing, the tablet
#   powers off cleanly. Power button starts it again. On a charger it stays on.
# - The CPU governor is kept at interactive (the firmware sets performance, always 1 GHz, late in
#   boot). interactive jumps to full speed on a touch, so taps answer fast, and idles at 60 MHz.
# - The clock starts at 1970 on every boot. While the screen is on it is set as soon as there is a
#   network, then every 10 minutes, from the internet or else from the laptop board server.
#   auto_time is off, so nothing else moves the clock.
# Delete this file to undo everything.
LIMIT=${1:-3600}
STEP=${2:-20}
WIFI_OFF_AFTER=120
LAPTOP=192.168.137.1

# The kernel wake lock "main" is active as long as the screen is on.
screen_on() {
  while read name count expire wake active rest; do
    if [ "$name" = '"main"' ]; then
      [ "$active" != "0" ]
      return
    fi
  done < /proc/wakelocks
  return 0
}

# The sound card reports RUNNING while anything plays.
playing() {
  while read line; do
    case "$line" in *RUNNING*) return 0;; esac
  done < /proc/asound/card0/pcm0p/sub0/status
  return 1
}

charging() {
  for f in /sys/class/power_supply/ac/online /sys/class/power_supply/usb/online; do
    read online < $f && [ "$online" = 1 ] && return 0
  done
  return 1
}

# Every web server sends its time: "Date: Fri, 25 Dec 2026 17:33:37 GMT". Anything else is ignored.
# toolbox date ignores -u, so TZ says that the time is UTC.
set_time() {
  for host in "www.gstatic.com 80" "$LAPTOP 8765"; do
    t=$( (echo "HEAD /generate_204 HTTP/1.0"; echo) | nc -w 3 $host 2>/dev/null | while read key day d mon y time rest; do
      [ "$key" = "Date:" ] || continue
      case $mon in
        (Jan) m=01;; (Feb) m=02;; (Mar) m=03;; (Apr) m=04;; (May) m=05;; (Jun) m=06;;
        (Jul) m=07;; (Aug) m=08;; (Sep) m=09;; (Oct) m=10;; (Nov) m=11;; (Dec) m=12;;
      esac
      hm=${time%:*}
      echo $y$m$d.${hm%:*}${hm#*:}${time##*:}
    done)
    case "$t" in
      20[0-9][0-9][01][0-9][0-3][0-9].[0-2][0-9][0-5][0-9][0-5][0-9]) TZ=UTC0 date -s "$t" > /dev/null; return 0 ;;
    esac
  done
  return 1
}

echo no_deep_sleep > /sys/power/wake_lock
sync=1
off=0
# Unknown at boot: Wi-Fi turned off with the screen stays off across a restart. Starting at 0 turns
# it on at the first check with the screen on.
wifi=0
while true; do
  sleep $STEP
  echo interactive > /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor
  if screen_on || playing; then
    off=0
  else
    off=$((off + STEP))
  fi
  if screen_on; then
    [ $wifi = 0 ] && { svc wifi enable; wifi=1; sync=2; }
    sync=$((sync - 1))
    if [ $sync -le 0 ]; then
      if set_time; then sync=30; else sync=1; fi
    fi
  elif [ $wifi = 1 ] && [ $off -ge $WIFI_OFF_AFTER ]; then
    svc wifi disable; wifi=0
  fi
  # Held here on a charger, so the hour starts when the charger is unplugged.
  [ $off -gt $WIFI_OFF_AFTER ] && charging && off=$WIFI_OFF_AFTER
  [ $off -ge $LIMIT ] && reboot -p
done
