#!/usr/bin/env bash
# Installs an APK on every Android Virtual Device, replacing the app's last
# install there. A stopped device is started with a window for the install and
# stopped again afterward, also when the install fails; a running one is left
# running. The app is not opened.
#
#   sim.sh <apk>
#
#   ANDROID  the Android CLI's command line, options included
#   ADB      adb
set -euo pipefail

apk="${1:?usage: sim.sh <apk>}"
read -r -a android <<< "${ANDROID:?ANDROID is not set; run through make sim}"
adb="${ADB:?ADB is not set; run through make sim}"

# serial_of <avd>: the adb serial of the running emulator of that AVD, if any.
serial_of() {
    local serial
    for serial in $("$adb" devices | awk '$1 ~ /^emulator-/ && $2 == "device" { print $1 }'); do
        if [ "$("$adb" -s "$serial" emu avd name | head -n 1 | tr -d '\r')" = "$1" ]; then
            echo "$serial"
            return
        fi
    done
}

started=()
stop_started() {
    local avd
    for avd in ${started[@]+"${started[@]}"}; do
        echo "stopping $avd"
        "${android[@]}" emulator stop "$avd" >/dev/null || echo "warning: could not stop $avd" >&2
    done
}
trap stop_started EXIT

avds="$("${android[@]}" emulator list)"
[ -n "$avds" ] || { echo "error: no Android Virtual Device exists" >&2; exit 1; }
for avd in $avds; do
    serial="$(serial_of "$avd")"
    if [ -z "$serial" ]; then
        echo "starting $avd"
        started+=("$avd")
        "${android[@]}" emulator start "$avd" >/dev/null
        serial="$(serial_of "$avd")"
        [ -n "$serial" ] || { echo "error: $avd started but adb does not see it" >&2; exit 1; }
    fi
    # The loop runs on the device, so $(getprop ...) must stay unexpanded here.
    # shellcheck disable=SC2016
    "$adb" -s "$serial" wait-for-device shell 'until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 1; done'
    echo "installing on $avd ($serial)"
    "$adb" -s "$serial" install -r "$apk" >/dev/null
done
