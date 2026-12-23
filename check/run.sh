API=$1; P=com.acestreamtvlink.tv; mkdir -p www s; adb root >/dev/null; sleep 3; adb wait-for-device
ffmpeg -v error -y -f lavfi -i testsrc=s=1280x720:r=25:d=600 -f lavfi -i sine=d=600 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -movflags +faststart www/film.mp4; ls -la www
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
awake(){ adb shell dumpsys window windows | grep -c KEEP_SCREEN_ON; }
adb install -r tv/build/outputs/apk/debug/tv-debug.apk; adb logcat -c
adb shell am start -n $P/.ActivationActivity; sleep 5; say activation "$(top)"; shot 00-activation; key HOME; sleep 2
adb forward tcp:8765 tcp:8765; say health "$(curl -s -m 5 localhost:8765/health)"
if [ $API -ge 29 ]; then
  say before "$(send play "{\"url\":\"$H/film.mp4\"}")"; sleep 12; say before-top "$(top)"
  adb shell appops set $P SYSTEM_ALERT_WINDOW allow
fi
say play "$(send play "{\"url\":\"$H/film.mp4\",\"title\":\"Test film\"}")"; sleep 12; say play-top "$(top)"; say keep-screen-on "$(awake)"; key DPAD_UP; sleep 1; shot 01-direct
for i in 1 2 3 4 5 6; do key DPAD_RIGHT; done; sleep 6; key DPAD_UP; sleep 1; shot 02-before-failure
halt; for i in 1 2 3 4 5 6 7 8 9 10 11 12; do key DPAD_RIGHT; done; sleep 45; shot 03-failed; say failed-keep-screen "$(awake)"
serve; adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb pull /sdcard/u.xml u.xml >/dev/null
xy=$(python3 -c "
import re;t=open('u.xml').read();m=re.search(r'resource-id=\"android:id/button1\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',t)
print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else print('')"); say retry-at "$xy"; [ -n "$xy" ] && adb shell input tap $xy; sleep 10; key DPAD_UP; sleep 1; shot 04-resumed
key BACK; sleep 3
say open "$(send open "{\"url\":\"$H/page.html\"}")"; sleep 15; shot 05-page
adb shell input keyevent --longpress DPAD_CENTER; sleep 1; shot 06-clicked
for i in $(seq 1 75); do echo input keyevent DPAD_UP; done > up.sh
adb shell "for i in \$(seq 1 34); do input keyevent DPAD_RIGHT; done" ; adb shell "for i in \$(seq 1 70); do input keyevent DPAD_RIGHT; done"; adb shell "for i in \$(seq 1 75); do input keyevent DPAD_UP; done"; shot 07-cursor-top
key DPAD_CENTER; sleep 2; shot 08-streams
key DPAD_DOWN; key DPAD_UP; key DPAD_CENTER; sleep 25; key DPAD_UP; sleep 1; shot 09-player; key DPAD_DOWN; sleep 1; shot 10-focus-streams; key DPAD_RIGHT; sleep 1; shot 11-focus-quality; key DPAD_CENTER; sleep 2; shot 12-quality; key BACK; sleep 1
key DPAD_UP; key DPAD_UP; sleep 1; shot 13-up-again
key BACK; sleep 6; PID=$(adb shell ps -A -o PID,NAME | grep -i sandboxed | awk '{print $1}'); say renderers $PID; [ -n "$PID" ] && adb shell kill -9 $PID; sleep 10; say after-crash "$(top)"; shot 14-after-crash
adb shell "settings put system system_locales uk-UA; setprop persist.sys.locale uk-UA; stop; start"; sleep 50; adb wait-for-device
adb shell am start -n $P/.ActivationActivity; sleep 8; key HOME; adb forward tcp:8765 tcp:8765; say uk "$(send open "{\"url\":\"$H/page.html\"}")"; sleep 20; shot 15-uk-page
key MENU; sleep 2; key DPAD_DOWN; key DPAD_UP; key DPAD_CENTER; sleep 25; key DPAD_UP; sleep 1; shot 16-uk-player
adb logcat -d | grep -E "AndroidRuntime|TvPlayback|TVWebView|Background activity|TVLink" | tail -60
exit 0
