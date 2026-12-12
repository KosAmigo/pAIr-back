-- 근거 질문 환불이 돌려준 차감 행을 가리키는 칸. 같은 차감을 두 번 돌려주지 못하게 NULL 이 아닌 값에만 유일 제약을 둔다.
-- 칸 추가와 인덱스만 한다: 옛 행은 NULL 로 두고, 옛 코드는 이 칸을 쓰지 않아도 그대로 돈다(팀 공용 RDS).
-- 다음 단계 없음(옛 행을 채우지 않는다)
ALTER TABLE credit_ledger ADD COLUMN refund_of_ledger_id BIGINT REFERENCES credit_ledger (ledger_id);
COMMENT ON COLUMN credit_ledger.refund_of_ledger_id IS '이 환불 행이 돌려준 차감 행의 원장 ID(근거 질문 환불만)';
CREATE UNIQUE INDEX uq_credit_ledger_refund_of ON credit_ledger (refund_of_ledger_id) WHERE refund_of_ledger_id IS NOT NULL;
