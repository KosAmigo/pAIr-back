-- 다시 채점할 때 지우던 이전 리포트를 이력으로 남긴다. 새 테이블 추가만 해서 옛 코드도 그대로 돈다.
-- attempt_reports(최신 1건)는 그대로이고, 이 표는 다시 채점 직전에 옛 리포트 사본을 쌓기만 한다.
CREATE TABLE attempt_report_history (
    history_id        BIGSERIAL PRIMARY KEY,
    attempt_id        BIGINT       NOT NULL,
    scheme            VARCHAR(16),
    total             INTEGER,
    report            JSONB        NOT NULL,
    reason            VARCHAR(40)  NOT NULL,
    report_updated_at TIMESTAMPTZ,
    archived_at       TIMESTAMPTZ  NOT NULL
);
COMMENT ON TABLE attempt_report_history IS '다시 채점으로 바뀌기 전의 이전 리포트 사본 (추가만 가능, 관리자 조회용)';
COMMENT ON COLUMN attempt_report_history.scheme IS '그 리포트의 채점 방식 (deduct 또는 additive)';
COMMENT ON COLUMN attempt_report_history.reason IS '남긴 이유 (RESCORE 등)';
CREATE INDEX attempt_report_history_attempt ON attempt_report_history (attempt_id, history_id DESC);
