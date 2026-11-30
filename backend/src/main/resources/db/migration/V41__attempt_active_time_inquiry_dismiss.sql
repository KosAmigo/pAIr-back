-- 자가진단 남은 시간을 "화면을 보고 푼 시간"으로 센다(2026-11-30). 이어 풀기에서 자리를 비운 시간까지 빠져 남은 시간이 음수가 되던 문제.
-- active_seconds: 응시 화면이 열려 있던 시간 합, active_at: 마지막으로 신호를 받은 시각. 칸 추가만 한다(팀 공용 RDS).
-- 이미 풀고 있던 응시는 0 에서 시작한다(이어 풀면 제한 시간이 처음부터 다시 주어진다).
ALTER TABLE attempts ADD COLUMN active_seconds BIGINT NOT NULL DEFAULT 0;
ALTER TABLE attempts ADD COLUMN active_at TIMESTAMPTZ NULL;

-- 관리자 콘솔 도입 문의: 처리된(승인·거절) 문의를 X 로 목록에서 숨긴 시각. 모든 관리자에게 함께 숨는다. 되살리면 다시 비운다
ALTER TABLE company_inquiries ADD COLUMN dismissed_at TIMESTAMPTZ NULL;
