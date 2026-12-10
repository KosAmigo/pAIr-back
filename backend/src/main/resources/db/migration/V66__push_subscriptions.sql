-- 브라우저 웹 푸시 구독. 새 테이블이라 옛 코드와 새 코드가 같은 스키마에서 돈다.
CREATE TABLE push_subscriptions (
    subscription_id BIGSERIAL PRIMARY KEY,
    user_id         BIGINT       NOT NULL,
    endpoint        VARCHAR(600) NOT NULL,
    p256dh          VARCHAR(200) NOT NULL,
    auth            VARCHAR(100) NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_push_subscriptions_endpoint UNIQUE (endpoint)
);

CREATE INDEX idx_push_subscriptions_user ON push_subscriptions (user_id);

COMMENT ON TABLE push_subscriptions IS '브라우저(기기)마다 하나. endpoint 는 브라우저 푸시 서비스가 정한 주소';
