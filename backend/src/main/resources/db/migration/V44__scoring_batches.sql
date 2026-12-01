-- 실전 시험(LIVE) 채점의 배치 작업. 응시 하나 = 행 하나. 서버를 다시 켜거나 두 대가 같이 돌아도 이어서 진행한다.
CREATE TABLE scoring_batches (
    batch_job_id  BIGSERIAL    PRIMARY KEY,
    attempt_id    BIGINT       NOT NULL REFERENCES attempts (attempt_id),
    scoring_id    BIGINT       NOT NULL REFERENCES scorings (scoring_id),
    round         INT          NOT NULL DEFAULT 0,
    batches       JSONB        NOT NULL DEFAULT '{}'::jsonb,
    known         JSONB        NOT NULL DEFAULT '{}'::jsonb,
    accepted_at   TIMESTAMPTZ  NOT NULL,
    deadline_at   TIMESTAMPTZ  NOT NULL,
    status        VARCHAR(20)  NOT NULL CHECK (status IN ('WAITING', 'DONE', 'FAILED')),
    fallback      BOOLEAN      NOT NULL DEFAULT FALSE,
    failures      INT          NOT NULL DEFAULT 0,
    error         TEXT,
    finished_at   TIMESTAMPTZ
);
-- 같은 응시에 열린(WAITING) 작업은 하나만
CREATE UNIQUE INDEX uq_scoring_batches_open ON scoring_batches (attempt_id) WHERE status = 'WAITING';

-- 채점 모델 호출이 배치(절반 가격)로 받은 것인지. 비용 통계가 할인을 반영한다
ALTER TABLE judge_calls ADD COLUMN batch BOOLEAN NOT NULL DEFAULT FALSE;
COMMENT ON COLUMN judge_calls.batch IS '배치 API로 받은 호출(50% 할인)';
