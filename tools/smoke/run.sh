#!/usr/bin/env bash
# Emulator smoke test (CI, ui-smoke.yml): installs the debug APK and screenshots the screens under test in
# cover-like and unfolded-like sizes, both shells. Prints the app's VCSmoke log lines and any crash.
set -u
PKG=com.adityaapte.virtualcockpit.next
ACT=$PKG/com.adityaapte.virtualcockpit.MainActivity
OUT=shots; mkdir -p $OUT
adb install -r -g /tmp/vc.apk || exit 1
adb shell pm grant $PKG android.permission.ACCESS_FINE_LOCATION
adb shell pm grant $PKG android.permission.ACCESS_COARSE_LOCATION
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb shell settings put system accelerometer_rotation 0
adb logcat -c
size() { adb shell wm size "$1"; adb shell settings put system user_rotation "$2"; sleep 2; }
launch() { adb shell am force-stop $PKG; sleep 1; adb shell am start -n $ACT "$@" >/dev/null; }
shot() { sleep "${2:-12}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
gfx() { adb shell dumpsys gfxinfo $PKG reset >/dev/null; sleep 10; echo "== gfx $1"; adb shell dumpsys gfxinfo $PKG | grep -E "Total frames|Janky|90th|95th" ; }

COVER=1080x2424; OPEN=2208x1840
# Standard shell
size $COVER 0; launch --es vc_shell std --es vc_demo air;                              shot s01_std_cover_pfd
launch --es vc_shell std --es vc_demo air --es vc_pane MAP;                            shot s02_std_cover_map
launch --es vc_shell std --es vc_demo ground --es vc_pane GROUND;                      shot s03_std_cover_taxi; gfx taxi
launch --es vc_shell std --es vc_demo ground --es vc_pane SPOT --es vc_cam TOWER;      shot s04_std_cover_tower 25
launch --es vc_shell std --es vc_demo ground --es vc_pane SPOT --es vc_cam CHASE;      shot s05_std_cover_chase 25
size $OPEN 1; launch --es vc_shell std --es vc_demo air;                               shot s06_std_open_land
# Glass Deck
size $COVER 0; launch --es vc_shell glass --es vc_demo air;                            shot s07_glass_cover_port 20
size $COVER 1; launch --es vc_shell glass --es vc_demo air;                            shot s08_glass_cover_land 20
size $OPEN 1;  launch --es vc_shell glass --es vc_demo air;                            shot s09_glass_open_land 25
size $OPEN 0;  launch --es vc_shell glass --es vc_demo air;                            shot s10_glass_open_port 20
size $OPEN 1;  launch --es vc_shell glass --es vc_demo ground --es vc_deck MAP;        shot s11_glass_open_land_map 20

echo "== VCSmoke log"; adb logcat -d -s VCSmoke:I | tail -60
echo "== crashes"; adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime" -A15 | head -120
echo "== GL/map errors"; adb logcat -d | grep -iE "maplibre.*(error|fail)|EGL_BAD|glError|SpotView" | tail -30
adb shell wm size reset
exit 0
