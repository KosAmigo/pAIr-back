#!/usr/bin/env bash
# 블루그린 배포 로컬 리허설. Docker 가 켜져 있어야 한다. 운영 docker-compose.prod.yml 과 deploy/bluegreen.sh 를 그대로 쓰고,
# 백엔드만 가짜 이미지(fake-backend)로 바꿔 다음을 확인한다:
#   1 예전 구성 → 블루그린 첫 전환(확인 없이는 거부)   2 진행 중인 AI 답변 스트림이 끊기지 않는 전환   8 프런트 배포용 gate 명령   9 서버 재시작
#   3 직전 버전으로 되돌리기   4 진행 중 회차가 있으면 배포 거부   5 새 색이 안 뜨면 그대로   6 전환 뒤 확인 실패하면 되돌림   7 정상 배포
# 사용: bash deploy/rehearsal/run.sh           (끝나면 컨테이너를 정리한다. 남기려면 KEEP=1)
set -uo pipefail
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
WORK="$HERE/work"
P=pairrehearsal

export COMPOSE_PROJECT_NAME=$P COMPOSE_PATH_SEPARATOR=: COMPOSE_FILE=docker-compose.yml:docker-compose.rehearsal.yml
export PAIR_DIR="$WORK" BASE_SERVICES=frontend SKIP_PULL=1 HEALTH_TRIES=8 ROUTER_SETTLE_SECONDS=2 STOP_TIMEOUT_SECONDS=60
export LEGACY_FRONT_FIX=0 SMOKE_URL=http://127.0.0.1:18080/api/tasks SMOKE_CURL_ARGS=""
export BACKEND_IMAGE_REPO=pair-fake-back  # 이미지 정리가 이 PC 의 진짜 pair-back 이미지를 건드리지 않게

winpath() { cygpath -m "$1" 2> /dev/null || echo "$1"; }  # Windows 의 Docker 는 /d/... 형식을 못 읽는다
PASS=0; FAILN=0
ok() { PASS=$((PASS + 1)); echo "  PASS  $*"; }
bad() { FAILN=$((FAILN + 1)); echo "  FAIL  $*"; }
expect() { if [ "$1" = "$2" ]; then ok "$3"; else bad "$3 (기대 '$2', 실제 '$1')"; fi; }
who() { curl -s -m 5 http://127.0.0.1:18080/api/whoami; }
bg() { (cd "$WORK" && bash "$ROOT/deploy/bluegreen.sh" "$@"); }
cmp_() { (cd "$WORK" && docker compose --env-file .env --env-file .bluegreen.env "$@"); }
status_of() { local s; s=$(docker inspect -f '{{.State.Status}}' "$1" 2> /dev/null) && echo "$s" || echo none; }
active_of() { grep -o 'backend-[a-z0-9-]*' "$WORK/router-state/upstream.conf" | head -1; }

cleanup() {
  [ "${KEEP:-0}" = 1 ] && return
  (cd "$WORK" 2> /dev/null && docker compose --env-file .env --env-file .bluegreen.env down -v --remove-orphans > /dev/null 2>&1)
  docker rm -f "$P-backend-1" > /dev/null 2>&1
  docker network rm "${P}_default" > /dev/null 2>&1
}
trap cleanup EXIT

echo "== 준비"
docker info > /dev/null 2>&1 || { echo "Docker 가 꺼져 있습니다"; exit 2; }
cleanup
rm -rf "$WORK" && mkdir -p "$WORK/rehearsal"
cp "$ROOT/docker-compose.prod.yml" "$WORK/docker-compose.yml"
cp -r "$ROOT/deploy/router" "$WORK/router"
cp "$HERE/docker-compose.rehearsal.yml" "$WORK/docker-compose.rehearsal.yml"
cp "$HERE/front.conf" "$WORK/rehearsal/front.conf"
echo "GRAFANA_ADMIN_PASSWORD=x" > "$WORK/.env"
: > "$WORK/vision.env"
for spec in v0:v0:normal v1:v1:normal v2:v2:normal v3:v3:normal v4:v4:normal vbadh:vbadh:badhealth vbada:vbada:badapp; do
  IFS=: read -r tag ver mode <<< "$spec"
  docker build -q -t "pair-fake-back:$tag" --build-arg VERSION="$ver" --build-arg MODE="$mode" "$(winpath "$HERE/fake-backend")" > /dev/null || { echo "이미지 빌드 실패"; exit 2; }
done

echo "== 1 예전 구성(컨테이너 $P-backend-1)에서 블루그린으로 첫 전환"
docker network create --label com.docker.compose.project=$P --label com.docker.compose.network=default "${P}_default" > /dev/null
docker run -d --name "$P-backend-1" --network "${P}_default" --network-alias backend -p 127.0.0.1:8181:8181 pair-fake-back:v0 > /dev/null
(cd "$WORK" && docker compose --env-file .env up -d --no-deps frontend > /dev/null 2>&1); sleep 2
expect "$(who)" "v0" "전환 전에는 예전 백엔드(v0)가 받는다"
BACKEND_TAG=v1 bg deploy > "$WORK/out1.log" 2>&1; expect "$?" "4" "확인 없이는 첫 전환을 거부한다(종료 코드 4)"
expect "$(who)" "v0" "거부했으니 그대로 v0"
LEGACY_CUTOVER=1 BACKEND_TAG=v1 bg deploy > "$WORK/out1b.log" 2>&1; expect "$?" "0" "LEGACY_CUTOVER=1 로 전환한다"
sleep 12  # 프런트 nginx 의 이름 캐시(10초)
expect "$(who)" "v1" "전환 뒤에는 v1 이 받는다"
expect "$(status_of $P-backend-1)" "none" "예전 백엔드는 지워졌다"
expect "$(active_of)" "backend-green" "받는 색은 green"

echo "== 2 진행 중인 AI 답변 스트림이 전환 중에도 끊기지 않는다"
curl -sN -m 60 http://127.0.0.1:18080/api/slow > "$WORK/stream.txt" 2>&1 &
STREAM=$!
sleep 2
BACKEND_TAG=v2 bg deploy > "$WORK/out2.log" 2>&1; expect "$?" "0" "v2 배포가 성공한다"
wait $STREAM
expect "$(wc -l < "$WORK/stream.txt" | tr -d ' ')" "12" "스트림이 12줄을 끝까지 받았다"
expect "$(grep -vc '^v1:' "$WORK/stream.txt" | tr -d ' ')" "0" "스트림은 끝까지 옛 버전(v1)이 처리했다"
expect "$(who)" "v2" "새 요청은 v2(blue)가 받는다"
expect "$(status_of $P-backend-green-1)" "exited" "옛 색(green)은 하던 일을 마치고 꺼졌다"
expect "$(active_of)" "backend-blue" "받는 색은 blue"
grep -q "graceful stop" <(docker logs "$P-backend-green-1" 2>&1) && ok "옛 색이 정상 종료(graceful)했다" || bad "옛 색이 정상 종료 로그가 없다"

echo "== 3 직전 버전으로 되돌리기"
bg rollback > "$WORK/out3.log" 2>&1; expect "$?" "0" "rollback 이 성공한다"
expect "$(who)" "v1" "직전 버전(v1)으로 돌아왔다"
expect "$(active_of)" "backend-green" "받는 색은 green"

echo "== 4 진행 중인 회차가 있으면 배포를 거부한다"
docker exec "$P-backend-green-1" touch /tmp/live
GATE_MODE=block GATE_WAIT_SECONDS=0 BACKEND_TAG=v3 bg deploy > "$WORK/out4.log" 2>&1; expect "$?" "3" "block 이면 진행 중인 회차가 있어 거부한다(종료 코드 3)"
expect "$(who)" "v1" "그대로 v1"
docker exec "$P-backend-green-1" rm -f /tmp/live

echo "== 5 새 색이 올라오지 않으면 지금 색은 그대로"
BACKEND_TAG=vbadh bg deploy > "$WORK/out5.log" 2>&1; expect "$?" "1" "새 색이 안 떠서 실패한다"
expect "$(who)" "v1" "사용자는 계속 v1 을 쓴다"
expect "$(active_of)" "backend-green" "받는 색은 그대로 green"
expect "$(status_of $P-backend-blue-1)" "exited" "뜨지 않은 새 색은 꺼 둔다"

echo "== 6 전환 뒤 확인이 실패하면 옛 색으로 되돌린다"
BACKEND_TAG=vbada bg deploy > "$WORK/out6.log" 2>&1; expect "$?" "1" "확인 실패로 배포가 실패한다"
expect "$(who)" "v1" "다시 v1 이 받는다"
expect "$(active_of)" "backend-green" "받는 색은 green"

echo "== 7 정상 배포"
BACKEND_TAG=v3 bg deploy > "$WORK/out7.log" 2>&1; expect "$?" "0" "v3 배포가 성공한다"
expect "$(who)" "v3" "v3 가 받는다"
expect "$(active_of)" "backend-blue" "받는 색은 blue"

echo "== 8 프런트 배포가 쓰는 gate 명령"
bg gate > "$WORK/out9a.log" 2>&1; expect "$?" "0" "회차가 없으면 통과한다"
docker exec "$P-backend-blue-1" touch /tmp/live
GATE_MODE=block GATE_WAIT_SECONDS=0 bg gate > "$WORK/out9b.log" 2>&1; expect "$?" "3" "block 이면 진행 중인 회차가 있을 때 막는다(종료 코드 3)"
grep -q '::error::.*[a-z가-힣.]$' "$WORK/out9b.log" && ! grep -qE '::error::.* [0-9]$' "$WORK/out9b.log" && ok "실패 문구 끝에 종료 코드가 붙지 않는다" || bad "실패 문구 끝에 종료 코드가 붙었다"
GATE_MODE=warn bg gate > "$WORK/out9c.log" 2>&1; expect "$?" "0" "GATE_MODE=warn 이면 진행 중인 회차가 있어도 통과하고 경고한다"
grep -q '::warning::진행 중이거나 곧 시작하는 실전 회차가 있지만' "$WORK/out9c.log" && ok "경고 문구가 로그에 남는다" || bad "경고 문구가 없다"
docker exec "$P-backend-blue-1" rm -f /tmp/live
bg unknowncmd > /dev/null 2>&1; expect "$?" "2" "모르는 명령은 종료 코드 2(프런트 배포가 옛 스크립트로 판단하는 값)"

echo "== 9 서버가 다시 켜진 경우(라우터가 먼저 뜨고 백엔드가 늦게 뜬다)"
docker stop -t 30 "$P-backend-blue-1" > /dev/null
docker restart "$P-backend-router-1" > /dev/null; sleep 3
expect "$(status_of $P-backend-router-1)" "running" "받는 백엔드가 꺼져 있어도 라우터는 뜬다"
[ "$(who)" != "v3" ] && ok "그동안 요청은 실패한다(라우터가 죽지는 않는다)" || bad "백엔드가 꺼졌는데 응답이 왔다"
docker start "$P-backend-blue-1" > /dev/null; sleep 8
expect "$(who)" "v3" "백엔드가 뜨면 따로 손대지 않아도 다시 받는다"

echo "== 10 진행 중인 회차가 있어도 GATE_MODE=warn 이면 배포된다"
ACTIVE_NOW=$(active_of | sed 's/backend-//')
docker exec "$P-backend-$ACTIVE_NOW-1" touch /tmp/live
GATE_MODE=warn BACKEND_TAG=v4 bg deploy > "$WORK/out10.log" 2>&1; expect "$?" "0" "회차가 진행 중이어도 배포가 성공한다"
expect "$(who)" "v4" "새 버전(v4)이 받는다"
grep -q '::warning::진행 중이거나 곧 시작하는 실전 회차가 있지만' "$WORK/out10.log" && ok "회차가 있었다는 경고가 로그에 남는다" || bad "경고가 없다"

echo "== 11 오래된 백엔드 이미지 정리"
for i in 0 1 2 3 4; do docker tag "pair-fake-back:v$i" "pair-fake-back:sha-t$i"; done
docker tag pair-fake-back:v1 pair-fake-back:rollback
has() { if docker image inspect "$1" > /dev/null 2>&1; then echo yes; else echo no; fi; }
KEEP_BACKEND_IMAGES=0 bg prune > "$WORK/out11.log" 2>&1; expect "$?" "0" "prune 이 성공한다"
expect "$(has pair-fake-back:sha-t0)" "no" "쓰지 않는 오래된 이미지(t0)는 지워졌다"
expect "$(has pair-fake-back:sha-t2)" "no" "쓰지 않는 오래된 이미지(t2)는 지워졌다"
expect "$(has pair-fake-back:sha-t1)" "yes" "rollback 태그가 가리키는 이미지(t1)는 남는다"
expect "$(has pair-fake-back:sha-t3)" "yes" "꺼 둔 옛 색이 쓰는 이미지(t3)는 남는다"
expect "$(has pair-fake-back:sha-t4)" "yes" "실행 중인 이미지(t4)는 남는다"
expect "$(who)" "v4" "정리 뒤에도 v4 가 받는다"
KEEP_BACKEND_IMAGES=0 bg prune > "$WORK/out11b.log" 2>&1; expect "$?" "0" "지울 것이 없어도 성공한다"

echo
echo "결과: 통과 $PASS, 실패 $FAILN"
[ "$FAILN" = 0 ]
