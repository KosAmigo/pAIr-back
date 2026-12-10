-- 서비스 공지(장애·점검 안내). 새 테이블이라 옛 코드와 새 코드가 같은 스키마에서 돈다.
CREATE TABLE service_announcements (
    announcement_id BIGSERIAL PRIMARY KEY,
    message         VARCHAR(200) NOT NULL,
    level           VARCHAR(10)  NOT NULL,
    created_by      BIGINT       NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL,
    ends_at         TIMESTAMPTZ,
    closed_at       TIMESTAMPTZ
);

COMMENT ON COLUMN service_announcements.level IS 'INFO, WARNING, ERROR';
COMMENT ON COLUMN service_announcements.ends_at IS '이 시각이 지나면 자동으로 내려간다. 없으면 관리자가 내릴 때까지';
COMMENT ON COLUMN service_announcements.closed_at IS '관리자가 내린 시각';
