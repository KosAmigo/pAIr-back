#!/bin/sh
# GHCR 에 올라간 샌드박스 이미지를 받아 pair-sandbox 이름으로 쓴다. build.sh 로 직접 빌드하지 않아도 운영과 같은 이미지가 된다.
# 사용: sh docker/sandbox/pull.sh [태그]   (기본 latest. 되돌리려면 sha-xxxxxxx)
# 이미지가 비공개면 먼저 docker login ghcr.io (read:packages 권한 토큰) 를 한다.
set -e
TAG="${1:-latest}"
IMAGE="${PAIR_SANDBOX_IMAGE:-ghcr.io/kosamigo/pair-sandbox}"
docker pull "$IMAGE:$TAG"
docker tag "$IMAGE:$TAG" pair-sandbox
docker image inspect pair-sandbox --format '받은 이미지: {{index .RepoDigests 0}}'
