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
# Standard shell
size $COVER 0; launch --es vc_shell std --es vc_demo air;                              shot s01_std_cover_pfd
launch --es vc_shell std --es vc_demo air --es vc_pane MAP;                            shot s02_std_cover_map
launch --es vc_shell std --es vc_fetch VOMM,12.9945,80.1709; sleep 75                     # taxi map + AD 2 for VOMM
launch --es vc_shell std --es vc_demo ground --es vc_pane GROUND;                      shot s03_std_cover_taxi 20; gfx taxi
launch --es vc_shell std --es vc_demo ground --es vc_pane CHARTS;                      shot s13_std_cover_charts 20; gfx charts
launch --es vc_shell std --es vc_demo ground --es vc_pane SPOT --es vc_cam TOWER;      shot s04_std_cover_tower 45
launch --es vc_shell std --es vc_demo ground --es vc_pane SPOT --es vc_cam CHASE;      shot s05_std_cover_chase 30
size $OPEN 0; launch --es vc_shell std --es vc_demo air;                               shot s06_std_open_land
size $COVER 0; launch --es vc_shell std;                                                            shot s12_std_cover_parked
# The three demos on VOMM's real taxiways (VCSmoke "demo" lines give the route, duration and gates)
size $COVER 0; launch --es vc_shell std --es vc_demo takeoff --es vc_pane GROUND;       shot s18_demo_takeoff_taxi 40
size $COVERL 0; launch --es vc_shell glass --es vc_demo scenic;                         shot s19_demo_scenic_hud 40
size $COVER 0; launch --es vc_shell std --es vc_demo landing --es vc_pane GROUND;       shot s20_demo_landing_start 10
size $COVERL 0; launch --es vc_shell glass --es vc_demo air;                            shot s21_glass_cover_land_rail 20
size $OPEN 0;  launch --es vc_shell glass --es vc_demo air --es vc_quad 1;                shot s22_glass_open_quad 25; gfx quad
# Brief redesign (16 Dec): setup, flight, library at cover/unfolded, portrait/landscape.
size $COVER 0;  launch --es vc_shell glass --es vc_plans clear --es vc_lens BRIEF;            shot s23_brief_cover_setup 15
size $OPEN 0;   launch --es vc_shell glass --es vc_lens BRIEF;                                shot s24_brief_open_setup 15
size $COVER 0;  launch --es vc_shell glass --es vc_plan VOMM,12.9945,80.1709,VICG,30.6735,76.7885 --es vc_lens BRIEF --es vc_brief FLIGHT;   shot s25_brief_cover_flight 15
size $COVERL 0; launch --es vc_shell glass --es vc_lens BRIEF --es vc_brief FLIGHT;           shot s26_brief_cover_land_flight 15
size $OPEN 0;   launch --es vc_shell glass --es vc_lens BRIEF --es vc_brief FLIGHT;           shot s27_brief_open_flight 15
size $OPENP 0;  launch --es vc_shell glass --es vc_lens BRIEF --es vc_brief LIBRARY;          shot s28_brief_open_port_library 15
# Glass Deck
size $COVER 0; launch --es vc_shell glass --es vc_demo air --es vc_cam TOWER;          shot s07_glass_cover_port 20
size $COVERL 0; launch --es vc_shell glass --es vc_demo air;                            shot s08_glass_cover_land 20
size $OPEN 0;  launch --es vc_shell glass --es vc_demo air;                            shot s09_glass_open_land 25
size $OPENP 0; launch --es vc_shell glass --es vc_demo air;                            shot s10_glass_open_port 20
size $OPEN 0;  launch --es vc_shell glass --es vc_demo ground --es vc_deck MAP;        shot s11_glass_open_land_map 20
size $COVER 0; launch --es vc_shell glass --es vc_demo air --es vc_hudpfd 1;              shot s14_glass_cover_pfd 20
size $OPENP 0; launch --es vc_shell glass --es vc_demo air --es vc_hudpfd 1;              shot s15_glass_open_port_pfd 20
size $OPEN 0;  launch --es vc_shell glass --es vc_demo air --es vc_full 1;                shot s16_glass_open_left_full 20
size $OPEN 0;  launch --es vc_shell glass --es vc_demo air --es vc_full 2;                shot s17_glass_open_right_full 20

# Sheet ✕ closes the sheet (279 Fold: Scenery's ✕ did nothing). Tap by content description, then look again.
xtap() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > "$OUT/ui_$1.xml"
  b=$(grep -o "content-desc=\"Close $1\"[^>]*bounds=\"[^\"]*\"" "$OUT/ui_$1.xml" | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ')
  set -- "$1" $b
  if [ $# -lt 5 ]; then echo "VCSmoke sheet $1: no close button found"; return; fi
  adb shell input tap $(( ($2 + $4) / 2 )) $(( ($3 + $5) / 2 )); sleep 3
  adb shell uiautomator dump /sdcard/ui2.xml >/dev/null 2>&1
  if adb shell cat /sdcard/ui2.xml | grep -q "Close $1\""; then echo "VCSmoke sheet $1: STILL OPEN after tap"; else echo "VCSmoke sheet $1: closed"; fi
}
for sh in Scenery Settings; do
  size $COVER 0; launch --es vc_shell glass --es vc_sheet $sh; sleep 15; xtap $sh; shot s29_sheet_${sh}_after_x 2
done

echo "== VCSmoke log"; adb logcat -d -s VCSmoke:I | grep -v "dual \(left\|right\)" | tail -80
echo "== crashes"; adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime" -A15 | head -120
echo "== GL/map errors"; adb logcat -d | grep -iE "maplibre.*(error|fail)|EGL_BAD|glError|SpotView" | tail -30
adb shell wm size reset; adb shell wm density reset
exit 0
