#!/bin/bash
# Exercises ops/nas-autodeploy.sh with fake curl and docker commands. Touches only a temporary folder.
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
mkdir -p "$T/bin" "$T/app" "$T/src"
cp -r "$ROOT"/{web,server,requirements.txt,Dockerfile,.dockerignore} "$T/app/"; rm -rf "$T/app/server/__pycache__"
cp "$ROOT/docker-compose.yml" "$T/app/docker-compose.yaml"
cp -r "$T/app"/{web,server,requirements.txt,Dockerfile,.dockerignore} "$T/src/"
cat >"$T/bin/curl" <<'C'
#!/bin/bash
for a; do url=$a; done
case $url in
  *info/refs*) printf '0000%s refs/heads/main\n003f%s refs/heads/deploy\n0000' "$(printf '0%.0s' {1..40})" "$(cat "$T/sha")" ;;
  *codeload*) mkdir -p "$T/pack/r" && rm -rf "$T/pack/r" && cp -r "$T/src" "$T/pack/r" && tar cz -C "$T/pack" r ;;
  *healthz) exit 22 ;; # the real server refuses /healthz from outside the container
  *) exit 0 ;;
esac
C
cat >"$T/bin/docker" <<'C'
#!/bin/bash
case "$*" in
  *" ps -q relay") echo cid; exit ;;
  "inspect "*) if [ -e "$T/broken" ] && grep -q "$(cut -c1-7 "$T/sha")" "$T/app/docker-compose.yaml"; then echo unhealthy; else echo healthy; fi; exit ;;
esac
echo "$*" >>"$T/docker.log"
case "$*" in *" build "*) [ ! -e "$T/nobuild" ] ;; *) exit 0 ;; esac
C
chmod +x "$T"/bin/*
export T
# The script puts system folders first, so the fakes are injected through BASH functions.
curl() { "$T/bin/curl" "$@"; }; docker() { "$T/bin/docker" "$@"; }; export -f curl docker
run() { APP=$T/app STATE=$T/state WAIT=${WAIT:-1} WINDOW=${WINDOW:-0} bash "$ROOT/ops/nas-autodeploy.sh" "$@" >"$T/out" 2>&1 || true; : >>"$T/docker.log"; }
commit() { head -c 20 /dev/urandom | od -An -tx1 | tr -d ' \n' >"$T/sha"; : >"$T/docker.log"; }
check() { if ! eval "$1"; then echo "FAIL: $2"; cat "$T/out"; exit 1; fi; echo "ok  $2"; }
WAIT=4; export WAIT

mkdir "$T/app/web/app"; echo apk >"$T/app/web/app/latest.json" # published by ops/Release.ps1, not part of the repository
commit; run
check '[ ! -s "$T/docker.log" ] && grep -q "다음 정각" "$T/out"' "첫 실행은 서버 적용 시각까지 기다린다"
run now
check 'grep -q "up -d" "$T/docker.log" && grep -q "relay:git-$(cut -c1-7 "$T/sha")" "$T/app/docker-compose.yaml"' "now는 서버를 바로 바꾼다"
check '[ "$(grep -c "./web:/app/web:ro" "$T/app/docker-compose.yaml")" = 1 ] && python3 -c "import yaml,sys; v=yaml.safe_load(open(sys.argv[1]))[\"services\"][\"relay\"][\"volumes\"]; assert v==[\"records:/data\",\"./web:/app/web:ro\"],v" "$T/app/docker-compose.yaml"' "웹 폴더 연결을 한 번만 추가한다"
run; check '[ ! -s "$T/out" ]' "바뀐 것이 없으면 아무것도 하지 않는다"

commit; echo '// new' >>"$T/src/web/app.js"; rm "$T/src/web/icon-mask.png"; before=$(stat -c %i "$T/app/web"); run
check '[ ! -s "$T/docker.log" ] && tail -1 "$T/app/web/app.js" | grep -q new && [ ! -e "$T/app/web/icon-mask.png" ] && [ "$(stat -c %i "$T/app/web")" = "$before" ]' "웹 변경은 서버를 건드리지 않고 적용한다"

commit; echo '# new' >>"$T/src/server/relay.py"; echo '// both' >>"$T/src/web/app.js"; run
check '[ ! -s "$T/docker.log" ] && ! grep -q both "$T/app/web/app.js"' "서버와 함께 바뀐 웹은 같이 기다린다"
WINDOW=60 run
check 'grep -q both "$T/app/web/app.js" && grep -q "up -d" "$T/docker.log"' "정해진 시각에 함께 적용한다"

good=$(cat "$T/app/docker-compose.yaml"); commit; echo 'bad' >>"$T/src/server/relay.py"; touch "$T/broken"; run now
check '[ "$(cat "$T/app/docker-compose.yaml")" = "$good" ] && ! tail -1 "$T/app/server/relay.py" | grep -q bad && grep -q "복구했습니다" "$T/out"' "켜지지 않으면 이전 버전으로 되돌린다"
WINDOW=60 run; check '[ ! -s "$T/out" ]' "실패한 버전을 반복하지 않는다"
rm "$T/broken"; commit; touch "$T/nobuild"; run now
check '! grep -q "up -d" "$T/docker.log" && [ "$(cat "$T/app/docker-compose.yaml")" = "$good" ]' "빌드가 실패하면 실행 중인 서버를 두고 되돌린다"
rm "$T/nobuild"; commit; ln -s index.html "$T/src/web/x.html"; run now
check '[ ! -e "$T/app/web/x.html" ] && grep -q "올바르지" "$T/out"' "링크 파일은 거부한다"
check '[ -z "$(ls -d "$T"/state/work.* "$T/state/lock" 2>/dev/null)" ]' "임시 파일을 남기지 않는다"
check '[ "$(cat "$T/app/web/app/latest.json")" = apk ]' "올려 둔 앱 파일은 건드리지 않는다"
echo "PASS"
