-- 리포트 근거 질문(자가진단 응시자 모드)의 크레딧 사유. 질문 1번에 REPORT_ASK(-)를 차감하고, 답을 못 만들면 REPORT_ASK_REFUND(+)로 돌려준다.
-- 응시 번호(attempt_id)는 남기지 않는다(응시당 사유 하나만 허용하는 유일 제약이 있고, 질문은 여러 번 할 수 있다). 칸·제약만 바꾼다(팀 공용 RDS).
ALTER TABLE credit_ledger DROP CONSTRAINT credit_ledger_reason_check;
ALTER TABLE credit_ledger ADD CONSTRAINT credit_ledger_reason_check
    CHECK (reason IN ('SIGNUP', 'PURCHASE', 'REFUND', 'ADJUST', 'ATTEMPT_START', 'ROLLBACK',
                      'CHAT_TURN', 'PURCHASE_REFUND', 'PURCHASE_REFUND_UNDO', 'TIER_REWARD',
                      'REPORT_ASK', 'REPORT_ASK_REFUND'));
ALTER TABLE credit_ledger DROP CONSTRAINT credit_ledger_reason_amount_check;
ALTER TABLE credit_ledger ADD CONSTRAINT credit_ledger_reason_amount_check
    CHECK ((reason IN ('SIGNUP', 'PURCHASE', 'REFUND', 'PURCHASE_REFUND_UNDO', 'TIER_REWARD', 'REPORT_ASK_REFUND') AND amount > 0)
        OR (reason IN ('ATTEMPT_START', 'ROLLBACK', 'CHAT_TURN', 'PURCHASE_REFUND', 'REPORT_ASK') AND amount < 0)
        OR reason = 'ADJUST');
