-- 시즌 티어 보상 크레딧 (pAIr-docs 기획/자가진단_MMR_티어_기획안.md §10.3, 2026-12-01).
-- 시즌이 끝나 결과(season_results)를 저장할 때, 순위가 있는 사람(랭킹 공개 + 배치 완료)에게 티어별 크레딧을 준다.
-- credit_ledger.season_id 로 어느 시즌 보상인지 남기고, (사용자, 시즌, 사유) 유일 인덱스로 한 시즌에 한 번만 지급한다
-- (관리자 다시 계산으로 시즌 결과를 다시 만들어도 두 번 주지 않는다). 칸·제약만 바꾼다(팀 공용 RDS).
ALTER TABLE credit_ledger ADD COLUMN season_id INT NULL;

ALTER TABLE credit_ledger DROP CONSTRAINT credit_ledger_reason_check;
ALTER TABLE credit_ledger ADD CONSTRAINT credit_ledger_reason_check
    CHECK (reason IN ('SIGNUP', 'PURCHASE', 'REFUND', 'ADJUST', 'ATTEMPT_START', 'ROLLBACK',
                      'CHAT_TURN', 'PURCHASE_REFUND', 'PURCHASE_REFUND_UNDO', 'TIER_REWARD'));
ALTER TABLE credit_ledger DROP CONSTRAINT credit_ledger_reason_amount_check;
ALTER TABLE credit_ledger ADD CONSTRAINT credit_ledger_reason_amount_check
    CHECK ((reason IN ('SIGNUP', 'PURCHASE', 'REFUND', 'PURCHASE_REFUND_UNDO', 'TIER_REWARD') AND amount > 0)
        OR (reason IN ('ATTEMPT_START', 'ROLLBACK', 'CHAT_TURN', 'PURCHASE_REFUND') AND amount < 0)
        OR reason = 'ADJUST');
-- 시즌 칸은 티어 보상에만 쓴다
ALTER TABLE credit_ledger ADD CONSTRAINT credit_ledger_season_check
    CHECK ((reason = 'TIER_REWARD') = (season_id IS NOT NULL));
CREATE UNIQUE INDEX credit_ledger_season_reward_once ON credit_ledger (user_id, season_id, reason)
    WHERE season_id IS NOT NULL;

COMMENT ON COLUMN credit_ledger.season_id IS '티어 보상의 시즌 번호(TIER_REWARD 일 때만)';
