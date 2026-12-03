-- 실전 회차·대상자 변경 감사 기록. 새 테이블 추가만 해서 옛 코드도 그대로 돈다.
-- 지우거나 고치는 코드는 없다. 대상자·회차를 나중에 지우거나 파기해도 남도록 대상(회사·회차·대상자)은 외래 키 없이 번호만 둔다.
-- 이름·이메일 같은 개인정보는 넣지 않는다 (summary 는 건수·바뀐 항목 같은 요약만).
CREATE TABLE exam_audit_logs (
    audit_id       BIGSERIAL PRIMARY KEY,
    company_id     BIGINT       NOT NULL,
    session_id     BIGINT,
    participant_id BIGINT,
    actor_id       BIGINT       NOT NULL,
    actor_role     VARCHAR(16)  NOT NULL,
    action         VARCHAR(40)  NOT NULL,
    summary        JSONB        NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL
);
COMMENT ON TABLE exam_audit_logs IS '콘솔에서 관리자·기업 담당자가 회차·대상자를 바꾼 기록 (추가만 가능)';
COMMENT ON COLUMN exam_audit_logs.actor_id IS '바꾼 사람의 계정 번호';
COMMENT ON COLUMN exam_audit_logs.summary IS '무엇을 어떻게 바꿨는지 요약 (개인정보 없음)';
CREATE INDEX exam_audit_logs_session ON exam_audit_logs (session_id, audit_id DESC);
CREATE INDEX exam_audit_logs_company ON exam_audit_logs (company_id, audit_id DESC);
