-- 추론 서버 켜기 요청 (pAIr-docs docs/intent/vision-server-start-request.md, 2026-12-01).
-- 서버 추론 감독 회차를 만들면 회차당 1건이 자동으로 쌓이고, 서버가 준비됨이 되면 handled_at 이 채워진다.
-- 회차 취소·감독 해제·종료 시각 경과 때는 행을 지운다. 새 표만 만든다(팀 공용 RDS).
CREATE TABLE vision_server_requests (
    request_id  BIGSERIAL   PRIMARY KEY,
    session_id  BIGINT      NOT NULL UNIQUE REFERENCES exam_sessions (session_id) ON DELETE CASCADE,
    created_at  TIMESTAMPTZ NOT NULL,
    handled_at  TIMESTAMPTZ
);
CREATE INDEX idx_vision_server_requests_pending ON vision_server_requests (created_at) WHERE handled_at IS NULL;
