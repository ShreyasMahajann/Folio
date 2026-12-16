#!/system/bin/sh
# Power rules for this tablet, run by init at boot (service flash_recovery in init.rc).
# - Deep sleep on this firmware never wakes, so a kernel wake lock keeps the tablet out of it.
# - With the screen off for 2 minutes, Wi-Fi goes off (the Wi-Fi dongle is the biggest drain).
#   It comes back as soon as the screen is on.
# - With the screen off for LIMIT seconds (1 hour) and no music playing, the tablet powers off
#   cleanly. Power button starts it again.
# - The CPU governor is kept at interactive (the firmware sets performance, always 1 GHz, late in
#   boot). interactive jumps to full speed on a touch, so taps answer fast, and idles at 60 MHz.
# - While the screen is on, the clock is set from the laptop board server every 10 minutes
#   (GET /time on tools/board/server.py). auto_time is off, so nothing else moves the clock.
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

# The server answers with the last line YYYYMMDD.hhmmss, in local time. Anything else is ignored.
set_time() {
  t=$( (echo "GET /time HTTP/1.0"; echo) | nc -w 3 $LAPTOP 8765 2>/dev/null | (while read l; do last=$l; done; echo $last))
  case "$t" in
    20[0-9][0-9][01][0-9][0-3][0-9].[0-2][0-9][0-5][0-9][0-5][0-9]) date -s "$t" > /dev/null ;;
    *) return 1 ;;
  esac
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
      if set_time; then sync=30; else sync=3; fi
    fi
  elif [ $wifi = 1 ] && [ $off -ge $WIFI_OFF_AFTER ]; then
    svc wifi disable; wifi=0
  fi
  [ $off -ge $LIMIT ] && reboot -p
done
