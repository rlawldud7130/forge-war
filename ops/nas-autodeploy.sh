#!/bin/bash
# Runs on the NAS every minute as a DSM scheduled task. See docs/자동배포.md.
#
#   web/ changed       -> copied at once, the board keeps running
#   server/ changed    -> rebuilt at the top of the hour, or at once with the argument "now"
#   new version broken -> previous version is restored and that commit is skipped
#
# Only the web and server files are taken from GitHub. The Compose file (volumes, permissions) and
# this script stay as installed on the NAS, so a push cannot change what the container may access.
set -uo pipefail
export PATH=/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin:$PATH TZ=Asia/Seoul

REPO=${REPO:-rlawldud7130/forge-war}
APP=${APP:-/volume1/docker/forge-war}
STATE=${STATE:-/usr/local/forge-war-autodeploy}
WINDOW=${WINDOW:-5} # server changes start within these first minutes of each hour
LOCAL=${LOCAL:-http://127.0.0.1:18765}
WAIT=${WAIT:-90}
MODE=${1:-auto}
LOG=$STATE/deploy.log

mkdir -p "$STATE" && chmod 700 "$STATE" || exit 1
log() { echo "$(date '+%F %T') $*" | tee -a "$LOG"; }
[ "$(wc -c <"$LOG" 2>/dev/null || echo 0)" -gt 500000 ] && tail -n 500 "$LOG" >"$LOG.1" && mv "$LOG.1" "$LOG"

# One run at a time. A lock left by a power cut expires after 30 minutes.
find "$STATE/lock" -maxdepth 0 -mmin +30 -exec rmdir {} \; 2>/dev/null
mkdir "$STATE/lock" 2>/dev/null || exit 0
WORK=$(mktemp -d "$STATE/work.XXXXXX")
trap 'rm -rf "$WORK"; rmdir "$STATE/lock"' EXIT

saved() { cat "$STATE/$1" 2>/dev/null; }
compose() { (cd "$APP" && docker compose -p forge-war -f "$FILE" "$@"); }
# /healthz answers only inside the container, so its result is read from Docker.
healthy() {
  local id; id=$(compose ps -q relay 2>/dev/null)
  [ -n "$id" ] && [ "$(docker inspect -f '{{.State.Health.Status}}' "$id" 2>/dev/null)" = healthy ] &&
    curl -fsS -m 5 -o /dev/null "$LOCAL/" && curl -fsS -m 5 -o /dev/null "$LOCAL/static/app.js"
}
due() { [ "$MODE" = now ] || [ $((10#$(date +%M))) -lt "$WINDOW" ]; }
fingerprint() { (cd "$1" && cat requirements.txt Dockerfile .dockerignore server/*.py | sha256sum | cut -c1-16); }

# Replaces files one by one inside the same folder, because the running container has it mounted.
sync_dir() {
  local from=$1 to=$2 f name
  mkdir -p "$to" && chmod 755 "$to"
  for f in "$from"/*; do
    [ -f "$f" ] || continue
    name=${f##*/}
    cp "$f" "$to/.$name.new" && chmod 644 "$to/.$name.new" && mv -f "$to/.$name.new" "$to/$name" || return 1
  done
  for f in "$to"/*; do
    [ -f "$f" ] && [ ! -e "$from/${f##*/}" ] && rm -f "$f"
  done
  return 0
}

FILE=
for f in docker-compose.yaml docker-compose.yml compose.yaml compose.yml; do [ -f "$APP/$f" ] && FILE=$f && break; done
[ -n "$FILE" ] || { log "Compose 파일이 없습니다: $APP"; exit 1; }

# The branch list needs no login and has no hourly API limit.
SHA=$(curl -fsS -m 20 "https://github.com/$REPO.git/info/refs?service=git-upload-pack" |
  tr -d '\000' | grep -aoE '[0-9a-f]{40} refs/heads/deploy$' | cut -c1-40)
[[ $SHA =~ ^[0-9a-f]{40}$ ]] || exit 0
[ "$SHA" = "$(saved done)" ] && exit 0
[ "$SHA" = "$(saved failed)" ] && [ "$MODE" != now ] && exit 0
# A server change already known to wait for the next hour needs no new download.
[ "$SHA" = "$(saved waiting)" ] && ! due && exit 0

NEW=$WORK/new; mkdir "$NEW"
curl -fsSL -m 120 "https://codeload.github.com/$REPO/tar.gz/$SHA" | tar xz --no-same-owner --strip-components=1 -C "$NEW" ||
  { log "내려받기 실패 ${SHA:0:7}"; exit 1; }
if [ -n "$(find "$NEW/web" "$NEW/server" "$NEW/requirements.txt" "$NEW/Dockerfile" "$NEW/.dockerignore" -type l 2>&1)" ] ||
  [ ! -s "$NEW/web/index.html" ] || [ ! -s "$NEW/web/app.js" ] || [ ! -s "$NEW/server/main.py" ]; then
  log "파일 구성이 올바르지 않아 건너뜁니다 ${SHA:0:7}"; echo "$SHA" >"$STATE/failed"; exit 1
fi

OLD=$WORK/old; mkdir "$OLD"
cp -r "$APP/web" "$APP/server" "$APP/requirements.txt" "$APP/Dockerfile" "$APP/.dockerignore" "$APP/$FILE" "$OLD/" || exit 1

if [ "$(fingerprint "$NEW")" = "$(saved server)" ]; then
  if sync_dir "$NEW/web" "$APP/web" && healthy; then
    echo "$SHA" >"$STATE/done"; log "웹 적용 ${SHA:0:7}"
  else
    sync_dir "$OLD/web" "$APP/web"; echo "$SHA" >"$STATE/failed"; log "웹 적용 실패, 이전 화면으로 복구 ${SHA:0:7}"; exit 1
  fi
  exit 0
fi

if ! due; then
  echo "$SHA" >"$STATE/waiting"; log "서버 변경은 다음 정각에 적용합니다 ${SHA:0:7}"; exit 0
fi

log "서버 적용 시작 ${SHA:0:7}"
put_files() {
  sync_dir "$1/server" "$APP/server" && sync_dir "$1/web" "$APP/web" &&
    cp "$1/requirements.txt" "$1/Dockerfile" "$1/.dockerignore" "$APP/"
}
wait_healthy() {
  local end=$((SECONDS + WAIT))
  while [ $SECONDS -lt $end ]; do sleep 3; healthy && return 0; done
  return 1
}
restore() {
  put_files "$OLD"; cp "$OLD/$FILE" "$APP/$FILE"
  echo "$SHA" >"$STATE/failed"
}
put_files "$NEW" || { restore; log "파일 복사 실패, 되돌렸습니다"; exit 1; }
sed -i -E "s|(image: *forge-war-relay:).*|\1git-${SHA:0:7}|" "$APP/$FILE"
grep -q '\./web:/app/web:ro' "$APP/$FILE" || sed -i -E 's|^( *)- records:/data *$|&\n\1- ./web:/app/web:ro|' "$APP/$FILE"

# The old container keeps serving while the new image is built.
if ! compose build relay >>"$LOG" 2>&1; then
  restore; log "빌드 실패, 실행 중인 서버는 그대로입니다 ${SHA:0:7}"; exit 1
fi
if compose up -d --no-deps relay >>"$LOG" 2>&1 && wait_healthy; then
  echo "$SHA" >"$STATE/done"; fingerprint "$NEW" >"$STATE/server"; rm -f "$STATE/waiting" "$STATE/failed"
  log "서버 적용 완료 ${SHA:0:7}"
  # Keep the three newest automatic images.
  docker images forge-war-relay --format '{{.Tag}}' | grep '^git-' | tail -n +4 |
    while read -r tag; do docker rmi "forge-war-relay:$tag" >/dev/null 2>&1; done
else
  compose logs --tail 40 relay >>"$LOG" 2>&1
  restore; compose up -d --no-deps --no-build relay >>"$LOG" 2>&1
  if wait_healthy; then log "새 서버가 켜지지 않아 이전 버전으로 복구했습니다 ${SHA:0:7}"
  else log "이전 버전 복구도 확인되지 않습니다. Container Manager를 확인하세요"; fi
  exit 1
fi
