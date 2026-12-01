-- 실전 시험 회차별 채점 방식: BATCH(Batch API, 비용 절반, 최대 10분 늦게) / IMMEDIATE(바로 호출, 정가). 기본값이 있어 이전 코드와 함께 돌아도 안전하다.
ALTER TABLE exam_sessions ADD COLUMN scoring_mode VARCHAR(10) NOT NULL DEFAULT 'BATCH';
ALTER TABLE exam_sessions ADD CONSTRAINT exam_sessions_scoring_mode_check CHECK (scoring_mode IN ('BATCH', 'IMMEDIATE'));
COMMENT ON COLUMN exam_sessions.scoring_mode IS '채점 방식(BATCH 배치 / IMMEDIATE 즉시). 백엔드 스위치 PAIR_SCORING_LIVE_BATCH=false 면 값과 상관없이 즉시';
