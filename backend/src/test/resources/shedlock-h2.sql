-- 주기 작업 잠금 표 (운영은 V45). 테스트 컨텍스트가 여러 개 떠도 한 번만 만든다
CREATE TABLE IF NOT EXISTS shedlock (
    name       VARCHAR(100) NOT NULL PRIMARY KEY,
    lock_until TIMESTAMP    NOT NULL,
    locked_at  TIMESTAMP    NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);
