API=$1; PART=$2; adb(){ timeout 60 "$(which -a adb | grep ^/ | head -1)" "$@"; }; P=com.acestreamtvlink.tv; mkdir -p www s; [ $API = 28 ] && adb root; sleep 3; adb wait-for-device; echo "@@ $API $PART start"
ffmpeg -v error -y -f lavfi -i testsrc=s=1280x720:r=25:d=60 -f lavfi -i sine=d=600 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -movflags +faststart www/film.mp4; ls -la www
cat > www/page.html <<'H'
<!doctype html><title>Test page</title><body style="background:#fff;font:40px sans-serif"><h1>Test page</h1><p id=o>0 clicks</p><button onclick="o.textContent=++n+' clicks'" style="position:fixed;left:40%;top:45%;width:20%;height:10%;font-size:40px">Click</button><div style="height:3000px"></div>
<script>n=0;for(const u of ['https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8','/other/index.m3u8'])fetch(u).catch(()=>{})</script>
H
cat > ng.conf <<N
worker_processes 1; pid $PWD/ng.pid; error_log /dev/null; events {} http { access_log off; types { text/html html; video/mp4 mp4; } server { listen 9000; root $PWD/www; } }
N
serve(){ nginx -c $PWD/ng.conf; }; halt(){ nginx -c $PWD/ng.conf -s stop; }
serve; H=http://10.0.2.2:9000
say(){ echo "@@ $API $*"; }
key(){ for k in "$@"; do adb shell input keyevent $k; done; }
shot(){ adb exec-out screencap -p > s/$1.png; ffmpeg -v error -y -i s/$1.png -vf scale=960:-1 -q:v 5 s/$1.jpg; echo "@@IMG $API-$1"; base64 -w 3000 s/$1.jpg; echo "@@END"; }
send(){ curl -s -m 10 -w ' HTTP %{http_code}\n' -X POST http://localhost:8765/$1 -H 'Content-Type: application/json' -d "$2"; }
top(){ adb shell dumpsys activity activities | grep -m1 -E 'mResumedActivity|ResumedActivity|topResumed'; }
awake(){ adb shell dumpsys window windows | grep -A12 "BrowserActivity" | grep -oE "fl=[^ ]*.*KEEP_SCREEN[A-Z_]*|KEEP_SCREEN_ON" | head -2 | cut -c1-120; adb shell dumpsys power | grep -i "WindowManager" | head -2; }
adb install -r -t tv/build/outputs/apk/debug/tv-debug.apk; adb logcat -c
adb shell am start -n $P/.ActivationActivity; sleep 5; say activation "$(top)"; shot 00-activation; key HOME; sleep 2
adb forward tcp:8765 tcp:8765; say health "$(curl -s -m 5 localhost:8765/health)"
page(){ say open "$(send open "{\"url\":\"$H/page.html\"}")"; sleep 14; }
bar(){ key DPAD_UP; sleep 1; shot $1-player; key DPAD_DOWN; sleep 1; shot $1-streams; key DPAD_RIGHT; sleep 1; shot $1-quality; key DPAD_CENTER; sleep 2; shot $1-list; }
case $PART in
access)
  say before "$(send play "{\"url\":\"$H/film.mp4\"}")"; sleep 8; say before-top "$(top)"
  adb shell appops set $P SYSTEM_ALERT_WINDOW allow
  page; say after-top "$(top)"; say second "$(send open "{\"url\":\"$H/page.html\"}")"; sleep 5
  key MENU; sleep 2; key DPAD_DOWN; sleep 1; key DPAD_CENTER; sleep 20; bar 33 ;;
player)
  page; adb shell 'i=0; while [ $i -lt 105 ]; do input keyevent DPAD_RIGHT; i=$((i+1)); done' & w=$!; sleep 45; wait $w
  adb shell 'i=0; while [ $i -lt 64 ]; do input keyevent DPAD_UP; i=$((i+1)); done'; shot 07-top
  key DPAD_CENTER; sleep 2; shot 08-list; key DPAD_DOWN; sleep 1; key DPAD_CENTER; sleep 18; say awake "$(awake)"; bar 28
  key BACK; sleep 1; key BACK; sleep 8; shot 14-back-to-page ;;
crash)
  page; PID=$(adb shell ps -A -o PID,NAME | grep -i sandboxed | awk '{print $1}'); say renderers $PID; [ -n "$PID" ] && adb shell kill -9 $PID; sleep 8; say after-crash "$(top)"; shot 15-after-crash
  PID=$(adb shell ps -A -o PID,NAME | grep -i sandboxed | awk '{print $1}'); say renderers $PID; [ -n "$PID" ] && adb shell kill -9 $PID; sleep 6; say after-second-crash "$(top)"
  say film "$(send play "{\"url\":\"$H/film.mp4\"}")"; sleep 8; say playing-awake "$(awake)"; key DPAD_CENTER; sleep 2; say paused-awake "$(awake)" ;;
esac
adb logcat -d | grep -E "FATAL|TvPlayback|TVWebView|Background activity|TVLink" | grep -v Media | tail -40
exit 0
