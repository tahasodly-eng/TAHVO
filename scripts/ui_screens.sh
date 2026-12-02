#!/usr/bin/env bash
# Drives a debug build of TAHVO on an emulator and captures screenshots.
# Runs on the CI host inside android-emulator-runner (adb is available).
set -x
PKG=com.tahatube.app
ACT=com.deniscerri.ytdl.MainActivity
OUT=ui_out
mkdir -p "$OUT"
LOG="$OUT/ui_log.txt"
: > "$LOG"

log() { echo "$(date -u +%T) $*" >> "$LOG"; }
shot() { sleep "${2:-3}"; dismiss_anr; adb exec-out screencap -p > "$OUT/$1.png"; log "shot $1"; }

# tap the centre of the first UI element whose text or content-desc contains $1
tap_text() {
  dismiss_anr
  timeout 25 adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1
  python3 - "$1" <<'EOF' > /tmp/tap.txt
import re, sys, html
needle = sys.argv[1]
xml = open('/tmp/ui.xml', encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    t = html.unescape(re.search(r'text="([^"]*)"', n).group(1)) if 'text="' in n else ''
    d = html.unescape(re.search(r'content-desc="([^"]*)"', n).group(1)) if 'content-desc="' in n else ''
    if needle in t or needle in d:
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            break
EOF
  if [ -s /tmp/tap.txt ]; then
    adb shell input tap $(cat /tmp/tap.txt)
    echo "tap '$1' at $(cat /tmp/tap.txt)" >> "$LOG"
    return 0
  fi
  echo "NOT FOUND: '$1'" >> "$LOG"
  return 1
}

# close "X isn't responding" system dialogs that the emulator shows while it settles
dismiss_anr() {
  for _ in 1 2 3; do
    timeout 25 adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb pull /sdcard/ui.xml /tmp/anr.xml >/dev/null 2>&1
    if grep -q "isn&apos;t responding\|isn't responding\|لا يستجيب" /tmp/anr.xml 2>/dev/null; then
      b=$(python3 -c "
import re,html
x=open('/tmp/anr.xml',encoding='utf-8').read()
for n in re.findall(r'<node [^>]*>',x):
    t=html.unescape((re.search(r'text=\"([^\"]*)\"',n) or [None,''])[1])
    if t in ('Wait','انتظار'):
        a=list(map(int,re.search(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]',n).groups())); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
")
      [ -n "$b" ] && adb shell input tap $b || adb shell input keyevent 4
      echo "dismissed ANR dialog" >> "$LOG"; sleep 2
    else
      return 0
    fi
  done
}

set_app_locale() {
  adb shell cmd locale set-app-locales $PKG --locales "$1" >> "$LOG" 2>&1
  log "app locale requested: $1 -> now: $(adb shell cmd locale get-app-locales $PKG 2>&1 | tr -d '\r')"
}

set_system_locale() {
  adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
  adb shell setprop persist.sys.locale "$1"
  adb shell setprop ctl.restart zygote
  sleep 8; adb wait-for-device
  for _ in $(seq 1 60); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break; sleep 3; done
  sleep 20
  log "system locale now: $(adb shell getprop persist.sys.locale | tr -d '\r')"
  dismiss_anr
}

# tap by text, otherwise at fixed coordinates (1080x2400 screen)
tap_or() { tap_text "$1" || { adb shell input tap $2 $3; log "tap fallback '$1' at $2 $3"; }; }

# tap the centre of the first element whose resource-id ends with $1
tap_id() {
  timeout 25 adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1
  c=$(python3 -c "
import re,sys
x=open('/tmp/ui.xml',encoding='utf-8').read()
for n in re.findall(r'<node [^>]*>',x):
    r=re.search(r'resource-id=\"([^\"]*)\"',n)
    if r and r.group(1).endswith('/$1'):
        a=list(map(int,re.search(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]',n).groups())); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
")
  if [ -n "$c" ]; then adb shell input tap $c; log "tap id $1 at $c"; return 0; fi
  log "NOT FOUND id: $1"; return 1
}

dump_text() { timeout 25 adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/$1.xml" >/dev/null 2>&1; }

APK=$(ls app/build/outputs/apk/github/debug/*x86_64*.apk | head -1)
adb install -r -g "$APK" >> "$LOG" 2>&1

# skip the first-run welcome wizard (debug build is debuggable, so run-as works)
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && echo \"<?xml version=\\\"1.0\\\" encoding=\\\"utf-8\\\" standalone=\\\"yes\\\" ?><map><boolean name=\\\"welcome_completed\\\" value=\\\"true\\\" /><boolean name=\\\"asked_auto_update_preferences\\\" value=\\\"true\\\" /><boolean name=\\\"update_app\\\" value=\\\"false\\\" /></map>\" > shared_prefs/${PKG}_preferences.xml'" >> "$LOG" 2>&1

adb shell cmd uimode night no
sleep 30
# the stock launcher keeps raising "isn't responding" on CI emulators and steals the screen; turn it off
adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
for l in com.google.android.apps.nexuslauncher com.android.launcher3; do adb shell pm disable-user --user 0 $l >> "$LOG" 2>&1; done
dismiss_anr
adb shell cmd locale set-app-locales $PKG --locales "" >> "$LOG" 2>&1
adb shell am force-stop $PKG
set_system_locale ar-EG

# ---- local test site: a page with two videos and an ad script ----
mkdir -p site
if command -v ffmpeg >/dev/null; then
  ffmpeg -hide_banner -loglevel error -y -f lavfi -i testsrc2=s=640x360:d=4:r=25 -f lavfi -i sine=d=4 -c:v libx264 -pix_fmt yuv420p -c:a aac -shortest site/clip_one.mp4
  ffmpeg -hide_banner -loglevel error -y -f lavfi -i smptebars=s=640x360:d=3:r=25 -f lavfi -i sine=f=660:d=3 -c:v libx264 -pix_fmt yuv420p -c:a aac -shortest site/clip_two.mp4
fi
cat > site/index.html <<'HTML'
<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Sample Videos Page</title>
<script async src="https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js"></script>
<script async src="https://www.googletagservices.com/tag/js/gpt.js"></script>
<script async src="https://cdn.taboola.com/libtrc/loader.js"></script>
</head>
<body style="font-family:sans-serif;padding:12px"><h2>Two videos</h2>
<video controls preload="metadata" width="100%" src="clip_one.mp4"></video>
<p>Second:</p>
<video controls preload="metadata" width="100%"><source src="clip_two.mp4" type="video/mp4"></video>
<script>setTimeout(function(){ window.open('https://example.com/popup'); }, 1500);</script>
</body></html>
HTML
: > "$OUT/server_requests.txt"
python3 scripts/test_page_server.py site "$OUT/server_requests.txt" &
SERVER=$!
adb reverse tcp:8765 tcp:8765 >> "$LOG" 2>&1
sleep 2

# ---- Arabic, light ----
adb shell am start -W -n $PKG/$ACT >> "$LOG" 2>&1
shot 01_home_ar 15
dump_text 01_home_ar
tap_text "Allow" || tap_text "السماح" || true
shot 02_home_ar 3

# words -> keyword search screen
tap_id tahvo_url_input; adb shell input text "funny%scats"; shot 03_typed_words_ar 1
adb shell input keyevent 66; shot 04_words_search_ar 20
adb shell input keyevent 4; sleep 3

# a direct video link -> analysis -> quality sheet
tap_id tahvo_url_input; adb shell input keyevent 123; for i in $(seq 1 30); do adb shell input keyevent 67; done
adb shell input text "http://127.0.0.1:8765/clip_one.mp4"
tap_id tahvo_go_btn
shot 05_quick_sheet_ar 25
dump_text 05_quick_sheet_ar
tap_text "صوت فقط"
shot 06_audio_queued_ar 2
sleep 30
adb shell "find /sdcard/Download /sdcard/Music -iname '*.mp3' -exec ls -l {} \\; 2>/dev/null" > "$OUT/mp3_files.txt" 2>&1
shot 07_results_ar 1
adb shell input keyevent 4
shot 08_back_home_ar 3
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/$ACT >> "$LOG" 2>&1
sleep 8

# browser tab: page, ad blocker strip, videos sheet, download
tap_id tahvoBrowserItem
shot 10_browser_start_ar 4
adb shell input text "http://127.0.0.1:8765/index.html"
adb shell input keyevent 66
shot 11_browser_page_ar 12
dump_text 11_browser_page_ar
tap_text "الفيديوهات" || tap_text "تنزيل"
shot 12_browser_sheet_ar 3
tap_text "تحديد الكل"
tap_text "تنزيل المحدد"
shot 13_browser_queued_ar 2
sleep 40
adb shell "find /sdcard/Download /sdcard/Movies /sdcard/Music -iname '*.mp4' -exec ls -l {} \; 2>/dev/null" > "$OUT/downloaded_files.txt" 2>&1
# add the page's site to My sites, then copy the address so the home screen offers it
tap_id browser_bookmark; shot 14_bookmarked_ar 1
tap_id browser_address; sleep 1; adb shell input keyevent 278; sleep 1; adb shell input keyevent 111
tap_id browser_close
shot 15_home_after_browser_ar 4
dump_text 15_home_after_browser_ar

tap_id downloadQueueMainFragment; shot 20_downloads_ar 4
tap_id historyFragment; shot 21_library_ar 4
tap_id homeFragment; sleep 2
tap_text "الأدوات والإعدادات"; shot 22_tools_ar 4
adb shell input keyevent 4; sleep 2
tap_id tahvo_sites_edit; shot 23_sites_edit_ar 2
tap_text "إضافة موقع"; shot 24_add_site_ar 2
adb shell input text "vimeo.com"; adb shell input keyevent 111; sleep 1; tap_id button1; shot 25_site_added_ar 2
tap_id tahvo_sites_edit; sleep 1

# ---- Arabic, dark ----
adb shell cmd uimode night yes
sleep 4
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/$ACT >> "$LOG" 2>&1
shot 30_home_ar_dark 10
tap_id downloadQueueMainFragment; shot 31_downloads_ar_dark 4
tap_id historyFragment; shot 32_library_ar_dark 4
tap_id tahvoBrowserItem; sleep 4; adb shell input text "http://127.0.0.1:8765/index.html"; adb shell input keyevent 66
shot 33_browser_ar_dark 10
tap_id browser_close; sleep 2

# ---- English, dark and light ----
adb shell am force-stop $PKG
set_system_locale en-US
adb shell cmd uimode night yes
adb shell am start -W -n $PKG/$ACT >> "$LOG" 2>&1
shot 40_home_en_dark 12
adb shell cmd uimode night no
sleep 3
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/$ACT >> "$LOG" 2>&1
shot 41_home_en 10
tap_id downloadQueueMainFragment; shot 42_downloads_en 4
tap_id historyFragment; shot 43_library_en 4
tap_id tahvoBrowserItem; sleep 4; adb shell input text "http://127.0.0.1:8765/index.html"; adb shell input keyevent 66
shot 44_browser_en 10
kill $SERVER 2>/dev/null

adb logcat -d -t 600 '*:E' > "$OUT/logcat_errors.txt" 2>&1 || true
adb logcat -d | grep -i -E "FATAL|AndroidRuntime" > "$OUT/crashes.txt" 2>&1 || true
exit 0
