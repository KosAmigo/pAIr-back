#!/usr/bin/env bash
# 매일 RDS 를 pg_dump 로 떠서 S3 의 db-backups/ 에 올린다(D1). 프리 티어라 RDS 자동 백업은 1일까지만 보관되므로, 그 앞 7일을 이 파일로 채운다.
# 7일이 지난 파일은 S3 수명 주기 규칙(db-backups/ 7일 뒤 삭제)이 지운다. 이 스크립트는 지우지 않는다(서버가 멈춰도 삭제는 이어진다).
# 복구: aws s3 cp s3://<버킷>/db-backups/<파일> . 로 받은 뒤 pg_restore -d <새 DB> --no-owner <파일>
#
# 서버의 ~/pair/application-secret.yml(배포 워크플로가 올린다)에서 DB 비밀번호와 S3 키를 읽는다. cron 은 deploy.yml 이 설치한다.
# 사용: bash db-backup.sh            (실패하면 종료 코드 1, 로그는 cron 이 ~/pair/logs/db-backup.log 에 남긴다)
# 환경 변수(선택): PAIR_DIR(~/pair) BACKUP_BUCKET(pair-files-storage) BACKUP_PREFIX(db-backups/)
set -euo pipefail

PAIR_DIR="${PAIR_DIR:-$HOME/pair}"
SECRET="$PAIR_DIR/application-secret.yml"
BUCKET="${BACKUP_BUCKET:-pair-files-storage}"
PREFIX="${BACKUP_PREFIX:-db-backups/}"
# RDS 가 PostgreSQL 18 이라 같은 판의 pg_dump 를 쓴다(낮은 판은 새 서버를 뜨지 못한다)
PG_IMAGE="${BACKUP_PG_IMAGE:-postgres:18-alpine}"
AWS_IMAGE="${BACKUP_AWS_IMAGE:-amazon/aws-cli:2.27.0}"
DEFAULT_DB_URL="jdbc:postgresql://pair-db.c9806yki8nbh.ap-northeast-2.rds.amazonaws.com:5432/pair"

log() { echo "[$(date -u +%Y-%m-%dT%H:%M:%SZ)] $*"; }
fail() { log "실패: $*"; exit 1; }
# application-secret.yml 의 "KEY: 값" 한 줄을 읽는다(따옴표는 벗긴다)
secret() { sed -nE "s/^$1:[[:space:]]*['\"]?([^'\"]*)['\"]?[[:space:]]*\$/\1/p" "$SECRET" | head -1; }

[ -r "$SECRET" ] || fail "$SECRET 이 없습니다"
DB_URL="$(secret PAIR_DB_URL)"; DB_URL="${DB_URL:-$DEFAULT_DB_URL}"
# jdbc:postgresql://host:port/db
HOSTPORT="${DB_URL#jdbc:postgresql://}"; DB_NAME="${HOSTPORT#*/}"; DB_NAME="${DB_NAME%%\?*}"; HOSTPORT="${HOSTPORT%%/*}"
DB_HOST="${HOSTPORT%%:*}"; DB_PORT="${HOSTPORT##*:}"; [ "$DB_PORT" = "$HOSTPORT" ] && DB_PORT=5432
DB_USER="$(secret PAIR_DB_USER)"; DB_USER="${DB_USER:-postgres}"
for key in PAIR_DB_PASSWORD AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY; do
  [ -n "$(secret "$key")" ] || fail "$key 가 비어 있습니다"
done

WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
chmod 700 "$WORK"
# 비밀값은 명령줄(ps 에 보인다) 대신 나만 읽는 env 파일로 넘긴다
umask 077
printf 'PGPASSWORD=%s\n' "$(secret PAIR_DB_PASSWORD)" > "$WORK/pg.env"
printf 'AWS_ACCESS_KEY_ID=%s\nAWS_SECRET_ACCESS_KEY=%s\nAWS_DEFAULT_REGION=ap-northeast-2\n' \
  "$(secret AWS_ACCESS_KEY_ID)" "$(secret AWS_SECRET_ACCESS_KEY)" > "$WORK/aws.env"

FILE="pair-$(date -u +%Y%m%dT%H%M%SZ).dump"
log "백업 시작: $DB_HOST/$DB_NAME → s3://$BUCKET/$PREFIX$FILE"
# -Fc: 압축된 사용자 정의 형식(pg_restore 로 표 하나만 되살릴 수도 있다). --no-owner: 다른 계정 DB 에도 되살릴 수 있게
docker run --rm --env-file "$WORK/pg.env" -v "$WORK:/out" "$PG_IMAGE" \
  pg_dump -h "$DB_HOST" -p "$DB_PORT" -U "$DB_USER" -d "$DB_NAME" -Fc --no-owner -f "/out/$FILE" \
  || fail "pg_dump 가 실패했습니다"
# 덤프가 깨지지 않았는지: 목차를 읽을 수 있고 users 표가 들어 있어야 한다
# 목차를 파일로 받은 뒤 찾는다(파이프로 grep -q 에 넘기면 grep 이 먼저 끝나 pg_restore 가 broken pipe 로 실패한다)
docker run --rm -v "$WORK:/out" "$PG_IMAGE" sh -c "pg_restore --list '/out/$FILE' > /out/list.txt" \
  || fail "덤프 목차를 읽지 못했습니다(덤프가 깨졌을 수 있습니다)"
grep -q "TABLE DATA public users " "$WORK/list.txt" || fail "덤프 목차에 users 표가 없습니다"
SIZE=$(wc -c < "$WORK/$FILE")
# S3 쪽 암호화(SSE-S3). 버킷은 공개 차단이 켜져 있다
docker run --rm --env-file "$WORK/aws.env" -v "$WORK:/out:ro" "$AWS_IMAGE" \
  s3 cp "/out/$FILE" "s3://$BUCKET/$PREFIX$FILE" --sse AES256 --only-show-errors \
  || fail "S3 업로드가 실패했습니다"
log "백업 완료: $FILE ($SIZE bytes)"
