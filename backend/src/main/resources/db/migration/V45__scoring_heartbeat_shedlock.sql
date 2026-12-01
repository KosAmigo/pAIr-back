-- 서버 두 대가 겹쳐 돌아도 안전하게(블루그린 준비, pAIr-docs 설계/블루그린_배포_설계.md 4.2·4.3)
-- 컬럼·표 추가만 해서 옛 코드도 그대로 돈다

-- 1) 채점 생존 신호: 채점하는 서버가 30초마다 heartbeat_at 을 갱신하고, 2분 넘게 끊긴 RUNNING 만 다른 서버가 다시 맡는다
ALTER TABLE scorings ADD COLUMN IF NOT EXISTS worker_id VARCHAR(100);
ALTER TABLE scorings ADD COLUMN IF NOT EXISTS heartbeat_at TIMESTAMPTZ;
COMMENT ON COLUMN scorings.worker_id IS '채점하는 서버(env:임의값). 이 값으로 생존 신호를 갱신한다';
COMMENT ON COLUMN scorings.heartbeat_at IS '마지막 생존 신호. 비어 있으면 started_at 으로 본다(V45 전 기록)';
CREATE INDEX IF NOT EXISTS scorings_running ON scorings (attempt_id) WHERE status = 'RUNNING';

-- 2) ShedLock: 같은 이름의 주기 작업을 한 번에 한 서버만 돌린다. 이름 앞에 env 를 붙여 운영과 로컬 서버는 따로 잠근다
CREATE TABLE IF NOT EXISTS shedlock (
    name       VARCHAR(100) NOT NULL PRIMARY KEY,
    lock_until TIMESTAMP    NOT NULL,
    locked_at  TIMESTAMP    NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);
COMMENT ON TABLE shedlock IS '주기 작업 잠금(ShedLock). name = env:작업 이름';
