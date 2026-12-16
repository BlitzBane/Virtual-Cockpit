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
adb emu geo fix 80.1709 12.9945 16 || true   # emulator GPS at VOMM, like a phone on the apron
adb logcat -c
size() { adb shell wm size "$1"; adb shell wm density 420; sleep 2; }
launch() { adb shell am force-stop $PKG; sleep 1; adb shell am start -n $ACT "$@" >/dev/null; }
shot() { sleep "${2:-12}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
gfx() {
  adb shell dumpsys gfxinfo $PKG reset >/dev/null; sleep 10; echo "== gfx $1"
  adb shell dumpsys gfxinfo $PKG framestats > /tmp/fs.txt
  grep -E "Total frames|Janky|90th|95th" /tmp/fs.txt
  # Mean ms per stage from framestats: input+anim+composition/layout (UI), draw record, sync, GPU.
  awk -F, '/^Flags,/{for(i=1;i<=NF;i++)h[$i]=i; next} h["Flags"] && $1=="0" && NF>10 {
     n++; ui+=($h["DrawStart"]-$h["HandleInputStart"]); dr+=($h["SyncQueued"]-$h["DrawStart"]);
     sy+=($h["IssueDrawCommandsStart"]-$h["SyncStart"]); gp+=($h["FrameCompleted"]-$h["IssueDrawCommandsStart"]) }
     END { if(n) printf "stages(ms) n=%d ui=%.1f draw=%.1f sync=%.1f gpu=%.1f\n", n, ui/n/1e6, dr/n/1e6, sy/n/1e6, gp/n/1e6 }' /tmp/fs.txt
}

# Galaxy Z Fold-like logical sizes at 420 dpi: cover ~411 dp wide, inner ~841x700 dp.
COVER=1080x2424; COVERL=2424x1080; OPEN=2208x1840; OPENP=1840x2208
# Launch-and-crash check only (Aditya 16 Dec: conserve tokens; features are checked on the Fold).
size $COVER 0; launch --es vc_shell std --es vc_demo ground --es vc_pane SPOT;          shot s01_std_cover_spot 30
size $OPEN 0;  launch --es vc_shell glass --es vc_demo air;                             shot s02_glass_open 20

echo "== VCSmoke log"; adb logcat -d -s VCSmoke:I | tail -15
echo "== crashes"; adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime" -A15 | head -120
echo "== GL/map errors"; adb logcat -d | grep -iE "maplibre.*(error|fail)|EGL_BAD|glError|SpotView|shader:|link:" | tail -30
adb shell wm size reset; adb shell wm density reset
exit 0
