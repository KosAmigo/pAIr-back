-- 채팅 질문의 크레딧을 AI 를 부르기 전에 먼저 차감한다(CHAT_HOLD, 금액은 음수, 대화 번호 없음).
-- 답을 저장할 때 같은 행의 사유를 CHAT_TURN 으로 바꾸고 대화 번호(turn_id)를 채우며, 답을 못 만들면 CHAT_REFUND(+)로 돌려준다
-- (환불 행은 돌려준 차감 행의 id 를 refund_of_ledger_id 에 남긴다).
-- 사유 목록과 금액 부호 제약에 두 값을 더하기만 한다(제약 완화): 칸은 바꾸지 않고, 옛 코드는 새 사유를 쓰지 않아 그대로 돈다(팀 공용 RDS).
-- 다음 단계 없음
ALTER TABLE credit_ledger DROP CONSTRAINT credit_ledger_reason_check;
ALTER TABLE credit_ledger ADD CONSTRAINT credit_ledger_reason_check
    CHECK (reason IN ('SIGNUP', 'PURCHASE', 'REFUND', 'ADJUST', 'ATTEMPT_START', 'ROLLBACK',
                      'CHAT_TURN', 'PURCHASE_REFUND', 'PURCHASE_REFUND_UNDO', 'TIER_REWARD',
                      'REPORT_ASK', 'REPORT_ASK_REFUND', 'CHAT_HOLD', 'CHAT_REFUND'));
ALTER TABLE credit_ledger DROP CONSTRAINT credit_ledger_reason_amount_check;
ALTER TABLE credit_ledger ADD CONSTRAINT credit_ledger_reason_amount_check
    CHECK ((reason IN ('SIGNUP', 'PURCHASE', 'REFUND', 'PURCHASE_REFUND_UNDO', 'TIER_REWARD', 'REPORT_ASK_REFUND', 'CHAT_REFUND') AND amount > 0)
        OR (reason IN ('ATTEMPT_START', 'ROLLBACK', 'CHAT_TURN', 'PURCHASE_REFUND', 'REPORT_ASK', 'CHAT_HOLD') AND amount < 0)
        OR reason = 'ADJUST');
