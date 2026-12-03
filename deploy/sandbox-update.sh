#!/usr/bin/env bash
# 샌드박스 서버의 이미지와 jar 를 갱신한다. 절차와 되돌리기는 pAIr-docs 설계/샌드박스_서버_운영.md 4.4절과 같다.
# 시험이 없는 시간에 쓴다. 재시작하는 동안(약 10초) 빌드·실행이 끊긴다.
#
# 사용 (저장소 루트에서):
#   SANDBOX_HOST=ubuntu@<샌드박스 서버 주소> SANDBOX_KEY=~/.ssh/piar.pem bash deploy/sandbox-update.sh
#   SANDBOX_HOST=... SANDBOX_KEY=... bash deploy/sandbox-update.sh --rollback     # 직전 이미지·jar 로 되돌리기
#   SANDBOX_TAG=sha-1a2b3c4 ...                                                   # 특정 이미지 버전으로(기본 latest)
set -euo pipefail

: "${SANDBOX_HOST:?SANDBOX_HOST 가 필요합니다 (예: ubuntu@1.2.3.4)}"
: "${SANDBOX_KEY:?SANDBOX_KEY 가 필요합니다 (예: ~/.ssh/piar.pem)}"
JAR_PATH=/home/ubuntu/pair-backend-0.0.1-SNAPSHOT.jar
# 이미지는 서버에서 빌드하지 않고 GHCR 에서 받는다(.github/workflows/sandbox-image.yml 이 한 번 빌드해 올린 것). 개발용 컴퓨터도 같은 이미지를 받는다.
# SANDBOX_TAG: 기본 latest, 되돌릴 때 sha-xxxxxxx, 직접 빌드하려면 build. 비공개 이미지면 GHCR_USER·GHCR_TOKEN(read:packages)을 준다
SANDBOX_IMAGE="${SANDBOX_IMAGE:-ghcr.io/kosamigo/pair-sandbox}"
SANDBOX_TAG="${SANDBOX_TAG:-latest}"
SSH=(ssh -i "$SANDBOX_KEY" -o StrictHostKeyChecking=accept-new "$SANDBOX_HOST")
SCP=(scp -i "$SANDBOX_KEY" -o StrictHostKeyChecking=accept-new)

rollback() {
  "${SSH[@]}" "docker tag pair-sandbox:before pair-sandbox && cp /home/ubuntu/pair-before.jar $JAR_PATH && sudo systemctl restart pair-sandbox; sleep 10; systemctl is-active pair-sandbox"
}

if [ "${1:-}" = "--rollback" ]; then
  rollback
  echo "되돌렸습니다. 화면에서 빌드·실행을 눌러 확인하세요."
  exit 0
fi

echo "1. jar 만들기"
(cd backend && ./gradlew bootJar --console=plain)
JAR=$(ls backend/build/libs/pair-backend-*-SNAPSHOT.jar | grep -v -- '-plain' | head -1)
LOCAL_SUM=$(shasum -a 256 "$JAR" | cut -d' ' -f1)

echo "2. 서버로 올리기 ($JAR)"
"${SCP[@]}" "$JAR" "$SANDBOX_HOST:/home/ubuntu/pair-new.jar"
"${SSH[@]}" "rm -rf /home/ubuntu/sandbox-new"
"${SCP[@]}" -r backend/docker/sandbox "$SANDBOX_HOST:/home/ubuntu/sandbox-new"
REMOTE_SUM=$("${SSH[@]}" "sha256sum /home/ubuntu/pair-new.jar | cut -d' ' -f1")
[ "$LOCAL_SUM" = "$REMOTE_SUM" ] || { echo "올린 jar 의 SHA-256 이 다릅니다. 중단합니다." >&2; exit 1; }

if [ "$SANDBOX_TAG" = "build" ]; then
  echo "3. 백업과 이미지 빌드 (서버에서 직접 빌드: GHCR 를 못 쓸 때만. 실패하면 jar 를 바꾸지 않는다)"
  "${SSH[@]}" "set -e; df -h / | tail -1; docker tag pair-sandbox pair-sandbox:before; cp $JAR_PATH /home/ubuntu/pair-before.jar; sh /home/ubuntu/sandbox-new/build.sh"
else
  echo "3. 백업과 이미지 받기 (GHCR 의 $SANDBOX_IMAGE:$SANDBOX_TAG. 실패하면 jar 를 바꾸지 않는다)"
  if [ -n "${GHCR_USER:-}" ] && [ -n "${GHCR_TOKEN:-}" ]; then
    # 비공개 이미지면 읽기 권한(read:packages) 토큰으로 로그인한다. 토큰은 서버 명령줄에 싣지 않고 표준 입력으로만 보낸다
    printf '%s' "$GHCR_TOKEN" | "${SSH[@]}" "docker login ghcr.io -u '$GHCR_USER' --password-stdin"
  fi
  "${SSH[@]}" "set -e; df -h / | tail -1; docker tag pair-sandbox pair-sandbox:before; cp $JAR_PATH /home/ubuntu/pair-before.jar; docker pull $SANDBOX_IMAGE:$SANDBOX_TAG; docker tag $SANDBOX_IMAGE:$SANDBOX_TAG pair-sandbox; docker image inspect pair-sandbox --format '받은 이미지: {{index .RepoDigests 0}}'"
fi

echo "4. jar 교체와 재시작"
"${SSH[@]}" "cp /home/ubuntu/pair-new.jar $JAR_PATH && sudo systemctl restart pair-sandbox; sleep 10; systemctl is-active pair-sandbox; ss -ltn | grep 8282"

echo "5. 동작 확인 (Java 테스트형, Python·C++ 출력 비교형)"
# 토큰은 서버 안에서만 읽고 출력하지 않는다
CHECK=$(cat <<'REMOTE'
TOKEN=$(sudo sed -n 's/^PAIR_RUN_REMOTE_TOKEN=//p' /etc/pair-sandbox.env)
call() { curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d "$1" http://localhost:8282/internal/run; }
ok=1
for body in \
  '{"sources":{"test/PingTest.java":"import org.junit.jupiter.api.Test;\nclass PingTest { @Test void ping() {} }\n"}}' \
  '{"sources":{"src/main.py":"print(int(input()) * 2)\n","cases/a.in":"21\n"}}' \
  '{"sources":{"src/main.cpp":"#include <iostream>\nint main() { int a; std::cin >> a; std::cout << a * 2 << std::endl; }\n","cases/a.in":"21\n"}}'; do
  out=$(call "$body")
  echo "$out" | grep -q '"compiled":true' && echo "$out" | grep -q '"failed":0' || ok=0
done
echo "CHECK_OK=$ok"
REMOTE
)
RESULT=$("${SSH[@]}" "$CHECK")
if echo "$RESULT" | grep -q 'CHECK_OK=1'; then
  echo "완료. 운영 화면에서 기존 Java 과제의 빌드·실행을 눌러 앱 서버와의 연결도 확인하세요."
else
  echo "동작 확인에 실패해 직전 이미지·jar 로 되돌립니다." >&2
  rollback
  exit 1
fi
