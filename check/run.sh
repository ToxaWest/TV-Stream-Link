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
adb shell "settings put global package_verifier_enable 0; settings put global verifier_verify_adb_installs 0"
APK=tv/build/outputs/apk/debug/tv-debug.apk; [ $PART = old ] && curl -sSLo old.apk https://github.com/ToxaWest/TV-Stream-Link/releases/download/1.4.1/tv-release.apk && APK=old.apk
adb install -r -t $APK; adb logcat -c; N=$PART
adb shell am start -n $P/.ActivationActivity; sleep 4; say $N activation "$(top)"; [ $API = 33 ] && shot $N-0-activation; key HOME; sleep 2
adb forward tcp:8765 tcp:8765
if [ $API = 33 ]; then
  say before "$(send play "{\"url\":\"$H/film.mp4\"}")"; sleep 6; say before-top "$(top)"; adb shell appops set $P SYSTEM_ALERT_WINDOW allow
fi
say $N hls "$(send open '{"url":"https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8","title":"Big Buck Bunny"}')"; sleep 16; say $N top "$(top)"
key DPAD_UP; sleep 1; key DPAD_DOWN; sleep 1; shot $N-1-bar; key DPAD_CENTER; sleep 2; shot $N-2-quality; key BACK; sleep 1; key BACK; sleep 3
say $N page "$(send open "{\"url\":\"$H/page.html\"}")"; sleep 12; key MENU; sleep 3; key DPAD_DOWN; sleep 2; shot $N-3-list; key DPAD_CENTER; sleep 14
key DPAD_UP; sleep 1; key DPAD_DOWN; sleep 1; shot $N-4-bar-streams
say $N focus "$(adb shell dumpsys window windows | grep -E 'mCurrentFocus|mFocusedApp' | tr '\n' ' ')"
if [ $API = 28 ]; then PID=$(adb shell pidof $P:browser); adb shell kill -3 $PID; sleep 2; adb shell "cat /data/anr/* | grep -A25 '\"main\"' | tail -26"; fi
adb logcat -d | grep -E "ANR|not responding|dispatching|FATAL|TvPlayback|TVWebView|Background activity" | grep -vE "Media req|HTTP 404" | tail -40
exit 0
