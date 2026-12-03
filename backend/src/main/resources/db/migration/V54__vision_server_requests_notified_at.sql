-- 추론 서버 준비 알림: 회차 생성자에게 "서버가 준비되었습니다" 메일을 보낸 시각. 비어 있으면 아직 안 보낸 것(실패 포함).
-- 널 허용 새 열만 추가라 옛 코드와 함께 돌아도 안전하다.
ALTER TABLE vision_server_requests ADD COLUMN notified_at TIMESTAMPTZ;
COMMENT ON COLUMN vision_server_requests.notified_at IS '회차 생성자에게 서버 준비 메일을 보낸 시각(실패하면 비움)';
