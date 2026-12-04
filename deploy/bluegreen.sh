#!/usr/bin/env bash
# 블루그린 배포 스크립트. 서버의 ~/pair 에서 deploy.yml 이 부른다(서버의 배포 잠금 flock 안에서). 로컬 리허설은 deploy/rehearsal/run.sh.
#
#   bluegreen.sh deploy     BACKEND_TAG 로 새 버전을 비어 있는 색에 띄우고, 확인한 뒤 라우터를 돌리고, 옛 색은 하던 일을 마친 뒤 끈다
#   bluegreen.sh rollback   꺼 둔 옛 색(직전 버전)을 다시 켜서 라우터를 돌린다. 새 이미지를 받지 않아 빠르다
#   bluegreen.sh status     지금 받는 색과 두 색의 상태를 보여 준다
#   bluegreen.sh gate       진행 중이거나 곧 시작하는 실전 회차가 없을 때만 통과(종료 코드 0). 프런트 배포(pAIr-front release.yml)가 부른다
#   bluegreen.sh prune      오래된 백엔드 이미지(sha-* 태그)를 지운다. deploy 가 성공하면 알아서 부른다(디스크가 차는 것을 막는다)
#
# 요청 흐름: Caddy → 프런트 nginx → backend-router(이름 backend, L4) → backend-blue 또는 backend-green.
# 받는 색은 router-state/upstream.conf 에 적힌다. 라우터를 reload 하면 새 연결만 새 색으로 가고, 이미 이어진 AI 답변·WebSocket 은 옛 색에 남는다.
# 새 색이 뜨지 않거나 전환 뒤 확인이 실패하면 옛 색이 그대로 받으므로 사용자는 영향이 없다(실패하면 새 색만 끈다).
#
# 환경 변수(모두 선택, 로컬 리허설이 바꿔 쓴다)
#   BACKEND_TAG            deploy 에 필요. 새 이미지 태그
#   GATE_MODE=block|warn   block(기본): 진행 중이거나 곧 시작하는 실전 회차가 있으면 끝나기를 기다리고, 그래도 있으면 배포하지 않고 실패한다.
#                          warn: 회차가 있어도 경고만 하고 배포한다(감독 연결이 잠깐 끊겼다 자동으로 다시 붙는다).
#                          deploy.yml, 프런트 release.yml 은 저장소 변수 PAIR_DEPLOY_GATE 로 정한다(비우면 block)
#   SKIP_GATE=1            진행 중인 실전 회차 확인을 건너뛴다(block 일 때 옛 색이 확인 기능이 없는 옛 버전이면, 지켜보며)
#   LEGACY_CUTOVER=1       블루그린 이전 구성(컨테이너 pair-backend-1)에서 처음 넘어갈 때 필요. 그 순간 몇 초 동안 일부 요청이 실패할 수 있다
#   GATE_WAIT_SECONDS=600  block 일 때 진행 중인 회차가 있으면 이 시간까지 기다렸다가 실패한다
#   STOP_TIMEOUT_SECONDS=420  옛 색에 종료 신호를 보낸 뒤 기다리는 최대 시간(compose 의 stop_grace_period 와 맞춘다)
#   LEGACY_FRONT_FIX=0     프런트가 포트를 열어 둔 옛 구성을 고치는 단계를 끈다(리허설의 프런트는 시험용 포트를 열어 둔다)
#   KEEP_BACKEND_IMAGES=3  prune 이 남기는 가장 최근 백엔드 이미지 수(실행 중·꺼 둔 옛 색이 쓰는 이미지와 rollback·latest 태그는 이 수와 상관없이 남긴다)
#   BACKEND_IMAGE_REPO     prune 이 정리할 백엔드 이미지 저장소 이름(기본 ghcr.io/kosamigo/pair-back, 리허설은 가짜 이미지로 바꾼다)
#   REFRESH_MONITORING=1   성공하면 prometheus·grafana 를 새로 만들어 설정 파일을 다시 읽게 한다(deploy.yml)
#   PAIR_DIR, COMPOSE_PROJECT_NAME, BASE_SERVICES, SKIP_PULL, SMOKE_URL, SMOKE_CURL_ARGS, HEALTH_TRIES, ROUTER_SETTLE_SECONDS: 리허설·서버 차이
set -euo pipefail

PAIR_DIR="${PAIR_DIR:-$HOME/pair}"
cd "$PAIR_DIR"
PROJECT="${COMPOSE_PROJECT_NAME:-pair}"
NETWORK="${PROJECT}_default"
STATE_DIR="$PAIR_DIR/router-state"
STATE_FILE="$STATE_DIR/upstream.conf"
TAGS_FILE="$PAIR_DIR/.bluegreen.env"
LEGACY="${LEGACY_CONTAINER:-${PROJECT}-backend-1}"
ROUTER="${PROJECT}-backend-router-1"
GATE_WAIT="${GATE_WAIT_SECONDS:-600}"
# warn(기본): 진행 중인 실전 회차가 있어도 경고만 하고 배포한다. block: 회차가 끝나기를 기다리고, 그래도 있으면 실패한다
GATE_MODE="${GATE_MODE:-block}"
STOP_TIMEOUT="${STOP_TIMEOUT_SECONDS:-420}"
HEALTH_TRIES="${HEALTH_TRIES:-36}"
SETTLE="${ROUTER_SETTLE_SECONDS:-3}"
BASE_SERVICES="${BASE_SERVICES:-frontend caddy redis}"
DOMAIN="${PAIR_DOMAIN:-kosamigo.duckdns.org}"
SMOKE_URL="${SMOKE_URL:-https://$DOMAIN/api/tasks}"
SMOKE_CURL_ARGS="${SMOKE_CURL_ARGS---resolve $DOMAIN:443:127.0.0.1}"

log() { echo "[bluegreen] $*"; }
fail() { echo "::error::$1" >&2; exit "${2:-1}"; }

touch .env "$TAGS_FILE" vision.env  # vision.env: 추론 서버 설정(deploy.yml 이 써 둔다). 없으면 compose 가 시작하지 않아 빈 파일을 만든다
compose() { docker compose --env-file .env --env-file .bluegreen.env "$@"; }  # PAIR_DIR 로 이동해 있어 상대 경로로 쓴다

port_of() { case "$1" in blue) echo 8181 ;; green) echo 8182 ;; *) fail "알 수 없는 색: $1" ;; esac; }
other_of() { case "$1" in blue) echo green ;; green) echo blue ;; *) fail "알 수 없는 색: $1" ;; esac; }
container_of() { echo "${PROJECT}-backend-$1-1"; }
tag_var_of() { case "$1" in blue) echo BLUE_TAG ;; green) echo GREEN_TAG ;; esac; }
exists() { docker inspect "$1" > /dev/null 2>&1; }
running() { [ "$(docker inspect -f '{{.State.Running}}' "$1" 2> /dev/null || echo false)" = true ]; }

# 지금 받는 색: blue | green | legacy(블루그린 이전 구성) | none(백엔드가 하나도 없음)
active_color() {
  local color=""
  # 상태 파일이 예전 구성의 컨테이너를 가리키면(넘어가다 멈춘 경우) blue·green 이 아니라 legacy 로 본다
  if [ -f "$STATE_FILE" ]; then color=$(grep -o 'backend-\(blue\|green\)' "$STATE_FILE" | head -1 | sed 's/backend-//' || true); fi
  if [ -n "$color" ]; then
    echo "$color"
  elif exists "$LEGACY"; then
    echo legacy
  else
    echo none
  fi
}

health_ok() { curl -fsS -m 5 "http://127.0.0.1:$1/actuator/health/core" 2> /dev/null | grep -q '"status":"UP"'; }

wait_healthy() { # color
  local color=$1 port c restarts i
  port=$(port_of "$color")
  c=$(container_of "$color")
  for i in $(seq 1 "$HEALTH_TRIES"); do
    if health_ok "$port"; then log "$color 이(가) 올라왔습니다"; return 0; fi
    restarts=$(docker inspect -f '{{.RestartCount}}' "$c" 2> /dev/null || echo 0)
    if [ "${restarts:-0}" -ge 2 ]; then echo "::error::$color 이(가) 시작하다 계속 종료됩니다 (재시작 ${restarts}회)"; break; fi
    sleep 5
  done
  docker logs --tail 60 "$c" 2>&1 || true
  return 1
}

write_upstream() { # color | container(legacy)
  mkdir -p "$STATE_DIR"
  local target=$1
  case "$1" in blue | green) target="backend-$1" ;; esac
  printf 'map $server_port $backend_target { default %s:8180; }\n' "$target" > "$STATE_FILE.tmp"
  mv -f "$STATE_FILE.tmp" "$STATE_FILE"
}

reload_router() {
  docker exec "$ROUTER" nginx -t > /dev/null 2>&1 || { docker exec "$ROUTER" nginx -t || true; fail "라우터 설정이 올바르지 않습니다"; }
  docker exec "$ROUTER" nginx -s reload
  sleep "$SETTLE"
}

ensure_router() {
  mkdir -p "$STATE_DIR"
  compose up -d --no-deps backend-router
  local i
  for i in $(seq 1 20); do running "$ROUTER" && return 0; sleep 1; done
  fail "라우터가 뜨지 않았습니다 (docker logs $ROUTER)"
}

# 프런트·Caddy·Redis 처럼 색과 상관없는 서비스. 없으면 만들고, 떠 있는 것은 건드리지 않는다
ensure_base_services() {
  # 예전 구성의 frontend 가 서버의 80 포트를 잡고 있으면 Caddy 가 뜨지 못한다. 그때만(HTTPS 전환 첫 배포)
  # 지금 떠 있는 이미지 그대로 새 구성으로 다시 만들어 포트를 비운다
  local front_id front_image
  front_id=$(compose ps -aq frontend 2> /dev/null | head -1 || true)
  if [ "${LEGACY_FRONT_FIX:-1}" = 1 ] && [ -n "$front_id" ] && [ "$(docker inspect -f '{{len .HostConfig.PortBindings}}' "$front_id")" != 0 ]; then
    front_image=$(docker inspect -f '{{.Config.Image}}' "$front_id")
    FRONTEND_TAG="${front_image##*:}" compose up -d --no-deps --force-recreate frontend
  fi
  # shellcheck disable=SC2086
  compose up -d --no-deps --no-recreate $BASE_SERVICES
}

# 회차 확인 응답(본문과 마지막 줄에 응답 코드)
gate_fetch() { # port
  curl -sS -m 10 -w '\n%{http_code}' "http://127.0.0.1:$1/actuator/livesessions?within=10" 2> /dev/null
}

# 진행 중이거나 곧 시작하는 실전 회차가 없을 때만 통과(0). 기다리다 시간이 지나면 1, 확인하지 못하면 2
gate_check() { # port
  local port=$1 waited=0 body code json
  while true; do
    body=$(gate_fetch "$port") || { log "회차 확인 요청이 실패했습니다"; return 2; }
    code=$(printf '%s' "$body" | tail -n 1)
    json=$(printf '%s' "$body" | sed '$d')
    [ "$code" = 200 ] || { log "회차 확인 응답 코드가 $code 입니다"; return 2; }
    if printf '%s' "$json" | grep -q '"blocked":false'; then log "진행 중인 실전 회차가 없습니다 ($json)"; return 0; fi
    log "배포를 기다립니다: $json (${waited}초/${GATE_WAIT}초)"
    [ "$waited" -ge "$GATE_WAIT" ] && return 1
    sleep 30
    waited=$((waited + 30))
  done
}

# 모니터링 설정 파일은 컨테이너를 새로 만들어야 읽는다(deploy.yml 이 REFRESH_MONITORING=1 로 부른다)
refresh_monitoring() {
  [ "${REFRESH_MONITORING:-0}" = 1 ] || return 0
  compose up -d --force-recreate --no-deps prometheus alertmanager grafana > /dev/null 2>&1 || log "모니터링을 다시 띄우지 못했습니다(배포에는 영향 없음)"
}

# GATE_MODE=warn 일 때: 회차를 확인해 알리기만 한다(막지 않는다). 감독 연결은 자동 재연결로 이어지지만 그 사이 감독 공백이 생긴다
warn_live_sessions() { # active color
  local body json
  body=$(gate_fetch "$(port_of "$1")") || body=""
  json=$(printf '%s' "$body" | sed '$d')
  if printf '%s' "$json" | grep -q '"blocked":true'; then
    echo "::warning::진행 중이거나 곧 시작하는 실전 회차가 있지만 배포를 이어 갑니다(GATE_MODE=warn): $json. 감독 연결이 잠깐 끊겼다 자동으로 다시 붙고, 서버 추론 회차는 상시 저장 버퍼의 최대 10초 분 사진을 잃을 수 있습니다. 다시 막으려면 저장소 변수 PAIR_DEPLOY_GATE 를 지우거나 block 으로"
  elif [ -n "$json" ]; then
    log "진행 중인 실전 회차가 없습니다 ($json)"
  else
    log "진행 중인 회차를 확인하지 못했지만(받는 버전에 확인 기능이 없을 수 있습니다) 배포를 이어 갑니다"
  fi
}

# GATE_MODE=block(기본) 일 때: 진행 중이거나 곧 시작하는 실전 회차가 없을 때만 통과한다. 백엔드·프런트 배포가 같이 쓴다(감독 WebSocket 은 옮길 수 없어 끊긴다)
# 종료 코드: 3 회차가 끝나지 않음, 4 확인 못함(옛 버전 등), 5 받는 색이 비정상. GATE_MODE=warn 이면 알리기만 하고 항상 통과한다
require_no_live_session() { # active color
  local active=$1 rc
  if [ "$GATE_MODE" != block ]; then warn_live_sessions "$active"; return 0; fi
  health_ok "$(port_of "$active")" || fail "지금 받는 $active 가 정상이 아닙니다. 확인한 뒤 다시 실행하세요" 5
  set +e
  gate_check "$(port_of "$active")"
  rc=$?
  set -e
  [ "$rc" = 1 ] && fail "진행 중이거나 곧 시작하는 실전 회차가 ${GATE_WAIT}초 안에 끝나지 않아 실행하지 않았습니다. 감독 연결이 끊기지 않게 회차가 끝난 뒤 다시 실행하세요" 3
  [ "$rc" = 2 ] && fail "진행 중인 회차를 확인하지 못했습니다(지금 받는 버전에 확인 기능이 없을 수 있습니다). 지켜보며 SKIP_GATE=1 로 다시 실행하세요" 4
  return 0
}

smoke_check() { # 라우터까지 거친 실제 요청: 5xx·무응답이 아니면 통과
  local code
  # shellcheck disable=SC2086
  code=$(curl -sS -m 15 -o /dev/null -w '%{http_code}' --retry 6 --retry-delay 5 --retry-all-errors $SMOKE_CURL_ARGS "$SMOKE_URL" 2> /dev/null || echo 000)
  case "$code" in 2* | 3* | 4*) log "확인 요청 응답: $code"; return 0 ;; *) log "확인 요청이 실패했습니다 (응답 $code)"; return 1 ;; esac
}

save_tag() { # color tag
  local var
  var=$(tag_var_of "$1")
  grep -v "^$var=" "$TAGS_FILE" > "$TAGS_FILE.tmp" || true
  echo "$var=$2" >> "$TAGS_FILE.tmp"
  mv -f "$TAGS_FILE.tmp" "$TAGS_FILE"
}

# 오래된 백엔드 이미지를 지운다. 배포마다 sha-<커밋> 태그 이미지가 하나(약 1GB)씩 남아 디스크가 차기 때문이다(docker image prune 은 태그 없는 이미지만 지운다).
# 지우지 않는 것: 가장 최근 KEEP_BACKEND_IMAGES 개, 컨테이너(꺼 둔 옛 색 포함)가 쓰는 이미지, rollback·latest 태그가 가리키는 이미지.
# 지워도 옛 버전은 Actions > Deploy 가 GHCR 에서 다시 받아 올 수 있다. 실패해도 배포 결과에는 영향이 없다
prune_old_images() {
  local repo="${BACKEND_IMAGE_REPO:-ghcr.io/kosamigo/pair-back}" keep="${KEEP_BACKEND_IMAGES:-3}" protected=" " n=0 c ref id
  for c in $(docker ps -aq 2> /dev/null); do
    id=$(docker inspect -f '{{.Image}}' "$c" 2> /dev/null || true)
    protected="$protected${id#sha256:} "
  done
  for ref in "$repo:rollback" "$repo:latest"; do
    id=$(docker image inspect -f '{{.Id}}' "$ref" 2> /dev/null || true)
    protected="$protected${id#sha256:} "
  done
  # 만든 시각이 새것부터 나오게 정렬한다
  while IFS= read -r ref; do
    n=$((n + 1))
    if [ "$n" -le "$keep" ]; then continue; fi
    id=$(docker image inspect -f '{{.Id}}' "$ref" 2> /dev/null || true)
    if [ -z "$id" ]; then continue; fi
    case "$protected" in *" ${id#sha256:} "*) continue ;; esac
    if docker rmi "$ref" > /dev/null 2>&1; then log "오래된 이미지를 지웠습니다: $ref"; fi
  done < <(docker image ls "$repo" --format '{{.CreatedAt}}|{{.Repository}}:{{.Tag}}' 2> /dev/null | grep '|.*:sha-' | sort -r | cut -d'|' -f2 || true)
  return 0
}

# 옛 색: 새 연결이 더 오지 않으므로 종료 신호를 보내 하던 요청(AI 답변 스트림)과 채점을 마치게 하고 끈다
drain_old() { # color | legacy
  local old=$1
  if [ "$old" = legacy ]; then
    log "예전 구성의 백엔드($LEGACY)를 내립니다"
    docker network disconnect "$NETWORK" "$LEGACY" 2> /dev/null || true
    docker stop -t 30 "$LEGACY" > /dev/null || true
    docker rm "$LEGACY" > /dev/null 2>&1 || true
  elif [ "$old" != none ]; then
    log "$old 이(가) 하던 일을 마치고 꺼지기를 기다립니다 (최대 ${STOP_TIMEOUT}초)"
    compose stop -t "$STOP_TIMEOUT" "backend-$old" > /dev/null
  fi
}

# new 색으로 돌리고 확인한다. 실패하면 옛 색으로 되돌리고 1 을 돌려준다
switch_to() { # new old
  local new=$1 old=$2
  write_upstream "$new"
  reload_router
  if smoke_check; then return 0; fi
  log "전환 뒤 확인이 실패해 $old 로 되돌립니다"
  if [ "$old" = legacy ]; then write_upstream "$LEGACY"; else write_upstream "$old"; fi
  reload_router
  return 1
}

cmd_deploy() {
  local tag=${BACKEND_TAG:?BACKEND_TAG 가 필요합니다}
  local active new
  active=$(active_color)
  log "지금 받는 쪽: $active, 새 버전 태그: $tag"

  case "$active" in
    legacy)
      [ "${LEGACY_CUTOVER:-0}" = 1 ] || fail "블루그린 이전 구성이 돌고 있습니다. 처음 넘어가는 배포는 지켜보며 LEGACY_CUTOVER=1 로 실행하세요(Actions > Deploy > legacy_cutover). 옛 백엔드에는 회차 확인 기능이 없어 진행 중인 회차를 확인하지 못하고, 넘어가는 몇 초 동안 일부 요청이 실패할 수 있습니다." 4
      new=green
      ;;
    none) new=blue ;;
    blue | green)
      new=$(other_of "$active")
      if [ "${SKIP_GATE:-0}" = 1 ]; then
        log "진행 중인 회차 확인을 건너뜁니다(SKIP_GATE=1)"
      else
        require_no_live_session "$active"
      fi
      ;;
  esac

  # 되돌리기 대비: 지금 정상으로 도는 백엔드 이미지에 rollback 태그를 붙여 둔다(이미지 정리에서도 지워지지 않는다)
  local cur_container
  if [ "$active" = legacy ]; then cur_container=$LEGACY; elif [ "$active" != none ]; then cur_container=$(container_of "$active"); else cur_container=""; fi
  if [ -n "$cur_container" ] && exists "$cur_container"; then
    docker tag "$(docker inspect -f '{{.Image}}' "$cur_container")" ghcr.io/kosamigo/pair-back:rollback 2> /dev/null && log "되돌리기용으로 지금 이미지를 저장했습니다"
  fi

  ensure_base_services
  # 라우터가 없으면 지금 받는 쪽을 가리키게 먼저 띄운다(별칭 backend 가 생긴다)
  if ! running "$ROUTER"; then
    case "$active" in
      legacy) write_upstream "$LEGACY" ;;
      blue | green) write_upstream "$active" ;;
      none) write_upstream blue ;;
    esac
    ensure_router
  fi

  save_tag "$new" "$tag"
  [ "${SKIP_PULL:-0}" = 1 ] || compose pull "backend-$new"
  log "$new 에 새 버전을 띄웁니다"
  compose up -d --no-deps --force-recreate "backend-$new"
  if ! wait_healthy "$new"; then
    compose stop -t 30 "backend-$new" > /dev/null || true
    fail "새 버전($new)이 올라오지 않았습니다. 지금 받는 $active 는 그대로입니다" 1
  fi

  if [ "$active" = none ]; then
    write_upstream "$new"
    ensure_router
    reload_router
    smoke_check || fail "확인 요청이 실패했습니다" 1
    refresh_monitoring
    log "첫 백엔드($new)를 띄웠습니다"
    return 0
  fi

  switch_to "$new" "$active" || { compose stop -t 30 "backend-$new" > /dev/null || true; fail "전환 뒤 확인이 실패해 $active 로 되돌렸습니다" 1; }
  log "라우터를 $new 로 돌렸습니다"
  drain_old "$active"
  refresh_monitoring
  prune_old_images
  log "배포 완료: 받는 색 = $new (이전 $active 는 꺼 둡니다. 되돌리려면 rollback)"
}

cmd_rollback() {
  local active new
  active=$(active_color)
  case "$active" in
    blue | green) new=$(other_of "$active") ;;
    *) fail "되돌릴 색이 없습니다 (지금 받는 쪽: $active)" 1 ;;
  esac
  exists "$(container_of "$new")" || fail "$new 컨테이너가 없어 되돌릴 수 없습니다. Actions > Deploy 를 이전 sha 태그로 실행하세요" 1
  log "$active → $new(직전 버전)로 되돌립니다"
  compose up -d --no-deps --no-recreate "backend-$new"
  wait_healthy "$new" || fail "$new 가 올라오지 않았습니다. 지금 받는 $active 는 그대로입니다" 1
  switch_to "$new" "$active" || { compose stop -t 30 "backend-$new" > /dev/null || true; fail "되돌린 뒤 확인이 실패해 $active 로 다시 돌렸습니다" 1; }
  drain_old "$active"
  log "되돌리기 완료: 받는 색 = $new"
}

# 프런트 배포가 부른다: 프런트 컨테이너를 다시 만들면 그 컨테이너를 거치는 감독 WebSocket·AI 스트림이 끊기므로 회차가 없을 때만 통과한다
cmd_gate() {
  local active
  active=$(active_color)
  case "$active" in
    blue | green) require_no_live_session "$active" ;;
    *)
      [ "$GATE_MODE" != block ] && { log "받는 백엔드가 없어 진행 중인 회차를 확인하지 않습니다 (받는 쪽: $active)"; return 0; }
      fail "받는 백엔드가 없어 진행 중인 회차를 확인할 수 없습니다 (받는 쪽: $active)" 4
      ;;
  esac
}

cmd_status() {
  local active
  active=$(active_color)
  echo "받는 쪽: $active"
  [ -f "$STATE_FILE" ] && cat "$STATE_FILE"
  local c
  for c in blue green; do
    if exists "$(container_of "$c")"; then
      printf '%s: %s, 이미지 %s, ' "$c" "$(docker inspect -f '{{.State.Status}}' "$(container_of "$c")")" "$(docker inspect -f '{{.Config.Image}}' "$(container_of "$c")")"
      if health_ok "$(port_of "$c")"; then echo "정상"; else echo "응답 없음"; fi
    else
      echo "$c: 없음"
    fi
  done
  running "$ROUTER" && echo "라우터: 실행 중" || echo "라우터: 없음"
}

case "${1:-}" in
  deploy) cmd_deploy ;;
  rollback) cmd_rollback ;;
  status) cmd_status ;;
  gate) cmd_gate ;;
  prune) prune_old_images ;;
  *) echo "사용법: $0 deploy | rollback | status | gate | prune" >&2; exit 2 ;;
esac
