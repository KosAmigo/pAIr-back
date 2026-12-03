#!/usr/bin/env bash
# 정보주체(회원·응시자)가 자기 개인정보 열람·내려받기를 요청했을 때(C7), 그 사람의 데이터를 JSON 하나로 모은다.
# 절차(본인 확인, 기한, 보내는 법, 기록)는 pAIr-docs 설계/개인정보_열람_요청_처리.md. 이 스크립트는 읽기만 한다(DB 를 바꾸지 않는다).
#
# 사용 (DB 에 붙을 수 있는 곳: 운영 서버 ~/pair, 또는 팀원 공유기의 저장소 루트):
#   bash user-data-export.sh user@example.com > pair-export-<날짜>.json
#   PAIR_DIR=. bash deploy/user-data-export.sh user@example.com > out.json   (저장소 루트의 application-secret.yml 로)
#
# 담는 것: 계정, 약관 동의, 로그인 세션 시각, 크레딧 원장·결제, 랭킹 점수·이력, 알림, 과제 신고·별점,
#          응시마다 작성한 코드·AI 대화·활동 기록·결과 리포트·문항 답, 실전 회차 참가(동의, 환경 점검 사진, 감독 이벤트, 사진 파일 목록).
# 빼는 것: 비밀번호·토큰 해시, 결제 키, 초대 토큰, 추론 키, AI 요청 원문(내부 프롬프트), 검토자 메모와 검토자 id(기업이 쓴 내용).
# 사진 파일 자체는 담지 않고 S3 키 목록만 준다. 보낼지 정한 뒤 aws s3 cp 로 받는다(보관 기간이 지나 지워졌으면 없다).
set -euo pipefail

EMAIL="${1:?이메일이 필요합니다: bash user-data-export.sh user@example.com}"
PAIR_DIR="${PAIR_DIR:-$HOME/pair}"
SECRET="$PAIR_DIR/application-secret.yml"
PG_IMAGE="${EXPORT_PG_IMAGE:-postgres:18-alpine}"
DEFAULT_DB_URL="jdbc:postgresql://pair-db.c9806yki8nbh.ap-northeast-2.rds.amazonaws.com:5432/pair"

# application-secret.yml 의 "KEY: 값" 한 줄을 읽는다(db-backup.sh 와 같은 방식)
secret() { sed -nE "s/^$1:[[:space:]]*['\"]?([^'\"]*)['\"]?[[:space:]]*\$/\1/p" "$SECRET" | head -1; }

[ -r "$SECRET" ] || { echo "$SECRET 이 없습니다 (PAIR_DIR 로 위치를 정합니다)" >&2; exit 1; }
DB_URL="$(secret PAIR_DB_URL)"; DB_URL="${DB_URL:-$DEFAULT_DB_URL}"
HOSTPORT="${DB_URL#jdbc:postgresql://}"; DB_NAME="${HOSTPORT#*/}"; DB_NAME="${DB_NAME%%\?*}"; HOSTPORT="${HOSTPORT%%/*}"
DB_HOST="${HOSTPORT%%:*}"; DB_PORT="${HOSTPORT##*:}"; [ "$DB_PORT" = "$HOSTPORT" ] && DB_PORT=5432
DB_USER="$(secret PAIR_DB_USER)"; DB_USER="${DB_USER:-postgres}"

WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
umask 077
# 비밀번호는 명령줄(ps 에 보인다) 대신 나만 읽는 env 파일로 넘긴다
printf 'PGPASSWORD=%s\n' "$(secret PAIR_DB_PASSWORD)" > "$WORK/pg.env"

# 이메일은 psql 변수로 넘겨 SQL 안에서 :'email' 로 쓴다(따옴표가 들어 있어도 SQL 이 깨지지 않는다)
docker run --rm -i --env-file "$WORK/pg.env" "$PG_IMAGE" \
  psql -h "$DB_HOST" -p "$DB_PORT" -U "$DB_USER" -d "$DB_NAME" -X -q -t -A -v ON_ERROR_STOP=1 -v email="$EMAIL" <<'SQL'
with
u as (select * from users where lower(email) = lower(:'email')),
p as (select * from exam_participants where lower(email) = lower(:'email')),
-- 응시 하나의 모든 내용. 회원 응시(user_id)와 실전 응시(participant_id)가 같은 모양을 쓴다
a as (
  select at.user_id, at.participant_id, at.started_at, jsonb_build_object(
    'attempt_id', at.attempt_id, 'task_id', at.task_id, 'task_title', (select t.title from tasks t where t.task_id = at.task_id),
    'mode', at.mode, 'status', at.status, 'language', at.language, 'assistant_model', at.assistant_model,
    'started_at', at.started_at, 'submitted_at', at.submitted_at, 'followups_done_at', at.followups_done_at,
    'active_seconds', at.active_seconds, 'deleted_at', at.deleted_at,
    'followup_questions', at.followup_questions, 'followup_answers', at.followup_answers,
    'files', (select coalesce(jsonb_agg(jsonb_build_object('path', f.path, 'content', f.content, 'updated_at', f.updated_at) order by f.path), '[]')
              from attempt_files f where f.attempt_id = at.attempt_id),
    'chat', (select coalesce(jsonb_agg(jsonb_build_object('turn_no', c.turn_no, 'role', c.role, 'content', c.content, 'model', c.model,
                                                          'created_at', c.created_at) order by c.turn_no, c.turn_id), '[]')
             from chat_turns c where c.attempt_id = at.attempt_id),
    'activity', (select coalesce(jsonb_agg(jsonb_build_object('type', e.type, 'detail', e.payload, 'at', e.created_at) order by e.created_at, e.event_id), '[]')
                 from attempt_events e where e.attempt_id = at.attempt_id),
    'choice_answers', (select coalesce(jsonb_agg(jsonb_build_object('question_id', x.question_id, 'choice_id', x.choice_id, 'answered_at', x.answered_at)), '[]')
                       from choice_answers x where x.attempt_id = at.attempt_id),
    'text_answers', (select coalesce(jsonb_agg(jsonb_build_object('question_id', x.question_id, 'content', x.content, 'answered_at', x.answered_at)), '[]')
                     from text_answers x where x.attempt_id = at.attempt_id),
    'report', (select r.report from attempt_reports r where r.attempt_id = at.attempt_id)
  ) as doc
  from attempts at
  where at.user_id in (select user_id from u) or at.participant_id in (select participant_id from p)
)
select jsonb_pretty(jsonb_build_object(
  'requested_email', :'email',
  'generated_at', now(),
  'account', (select jsonb_build_object('user_id', user_id, 'email', email, 'name', name, 'nickname', nickname, 'role', role,
                'member_status', member_status, 'company', (select c.name from companies c where c.company_id = u.company_id),
                'created_at', created_at, 'deleted_at', deleted_at, 'email_verified', email_verified, 'ranking_public', ranking_public,
                'records_purged_at', records_purged_at) from u),
  'consents', (select coalesce(jsonb_agg(jsonb_build_object('terms_version', terms_version, 'privacy_version', privacy_version,
                 'agreed_at', agreed_at) order by agreed_at), '[]') from user_consents where user_id in (select user_id from u)),
  'login_sessions', (select coalesce(jsonb_agg(jsonb_build_object('created_at', created_at, 'expires_at', expires_at) order by created_at), '[]')
                     from auth_refresh_sessions where user_id in (select user_id from u)),
  'credit_ledger', (select coalesce(jsonb_agg(jsonb_build_object('amount', amount, 'balance_after', balance_after, 'reason', reason,
                      'note', note, 'attempt_id', attempt_id, 'created_at', created_at) order by created_at, ledger_id), '[]')
                    from credit_ledger where user_id in (select user_id from u)),
  'credit_purchases', (select coalesce(jsonb_agg(jsonb_build_object('order_id', order_id, 'credits', credits, 'amount_krw', amount_krw,
                         'status', status, 'created_at', created_at, 'paid_at', paid_at, 'refunded_at', refunded_at) order by created_at), '[]')
                       from credit_purchases where user_id in (select user_id from u)),
  'rating', jsonb_build_object(
      'current', (select jsonb_agg(jsonb_build_object('season_id', season_id, 'mmr', mmr, 'rated_count', rated_count, 'updated_at', updated_at))
                  from user_ratings where user_id in (select user_id from u)),
      'seasons', (select coalesce(jsonb_agg(jsonb_build_object('season_id', season_id, 'mmr', mmr, 'tier', tier, 'rank_no', rank_no,
                    'rated_count', rated_count) order by season_id), '[]') from season_results where user_id in (select user_id from u)),
      'events', (select coalesce(jsonb_agg(jsonb_build_object('attempt_id', attempt_id, 'type', type, 'score', score, 'mmr_before', user_mmr_before,
                   'mmr_after', user_mmr_after, 'scored_at', scored_at) order by created_at, event_id), '[]') from rating_events where user_id in (select user_id from u))),
  'notifications', (select coalesce(jsonb_agg(jsonb_build_object('type', type, 'title', title, 'body', body, 'created_at', created_at,
                      'read_at', read_at) order by created_at), '[]') from notifications where user_id in (select user_id from u)),
  'task_issue_reports', (select coalesce(jsonb_agg(jsonb_build_object('task_id', task_id, 'category', category, 'question_number', question_number,
                           'message', message, 'status', status, 'created_at', created_at) order by created_at), '[]')
                         from task_issue_reports where user_id in (select user_id from u)),
  'task_stars', (select coalesce(jsonb_agg(jsonb_build_object('task_id', task_id, 'stars', stars, 'score', score, 'updated_at', updated_at)), '[]')
                 from task_stars where user_id in (select user_id from u)),
  'attempts', (select coalesce(jsonb_agg(doc order by started_at), '[]') from a where a.user_id in (select user_id from u)),
  'exam_participations', (select coalesce(jsonb_agg(jsonb_build_object(
      'participant_id', p.participant_id, 'name', p.name, 'email', p.email,
      'session', (select jsonb_build_object('title', s.title, 'company', (select c.name from companies c where c.company_id = s.company_id),
                    'starts_at', s.starts_at, 'ends_at', s.ends_at, 'proctoring', s.proctoring, 'server_vision', s.server_vision)
                  from exam_sessions s where s.session_id = p.session_id),
      'invited_at', p.invited_at, 'entered_at', p.entered_at, 'last_seen_at', p.last_seen_at, 'purged_at', p.purged_at,
      'proctor_consent', (select jsonb_build_object('version', pc.consent_version, 'consented_at', pc.consented_at, 'env_check', pc.env_check)
                          from proctor_consents pc where pc.participant_id = p.participant_id),
      'env_check_photos', (select coalesce(jsonb_agg(jsonb_build_object('stage', ep.stage, 'captured_at', ep.captured_at,
                             'storage_key', ep.storage_key, 'deleted_at', ep.deleted_at) order by ep.captured_at), '[]')
                           from env_check_photos ep where ep.participant_id = p.participant_id),
      'proctor_events', (select coalesce(jsonb_agg(jsonb_build_object('type', pe.type, 'started_at', pe.started_at, 'duration_ms', pe.duration_ms,
                           'confidence', pe.confidence, 'detail', pe.detail, 'review', pe.review, 'reviewed_at', pe.reviewed_at,
                           'snapshot_key', pe.snapshot_key, 'snapshot_deleted_at', pe.snapshot_deleted_at) order by pe.started_at), '[]')
                         from proctor_events pe where pe.participant_id = p.participant_id),
      'attempts', (select coalesce(jsonb_agg(doc order by started_at), '[]') from a where a.participant_id = p.participant_id)
    ) order by p.invited_at), '[]') from p)
));
SQL
