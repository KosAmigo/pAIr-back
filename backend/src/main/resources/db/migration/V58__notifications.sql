-- 콘솔 앱 안 알림(상단 종). 새 표만 만든다(팀 공용 RDS, 옛 코드와 함께 돌아도 안전).
-- dedupe_key 가 있으면 같은 사용자에게 같은 키의 알림은 한 번만 만든다(자동 발송 중복 방지). 비어 있으면 매번 새로 만든다.
CREATE TABLE notifications (
    notification_id BIGSERIAL    PRIMARY KEY,
    user_id         BIGINT       NOT NULL REFERENCES users (user_id) ON DELETE CASCADE,
    type            VARCHAR(40)  NOT NULL,
    title           VARCHAR(100) NOT NULL,
    body            VARCHAR(500) NOT NULL,
    link            VARCHAR(200),
    dedupe_key      VARCHAR(100),
    created_at      TIMESTAMPTZ  NOT NULL,
    read_at         TIMESTAMPTZ
);
CREATE INDEX idx_notifications_user_recent ON notifications (user_id, created_at DESC, notification_id DESC);
CREATE INDEX idx_notifications_user_unread ON notifications (user_id) WHERE read_at IS NULL;
CREATE UNIQUE INDEX uq_notifications_dedupe ON notifications (user_id, dedupe_key) WHERE dedupe_key IS NOT NULL;
COMMENT ON TABLE notifications IS '콘솔 앱 안 알림. user_id 본인만 읽는다';
