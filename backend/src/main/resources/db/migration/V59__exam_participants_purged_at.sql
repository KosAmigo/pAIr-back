-- 실전 응시자 개인정보 파기 표시(ParticipantRecordPurgeService). 컬럼·인덱스 추가만 해서 옛 코드도 그대로 돈다
ALTER TABLE exam_participants ADD COLUMN IF NOT EXISTS purged_at TIMESTAMPTZ;
COMMENT ON COLUMN exam_participants.purged_at IS '회차 종료(취소) 뒤 보관 기간이 지나 이름·이메일을 익명으로 바꾸고 응시 내용을 비운 시각. 비어 있으면 아직 파기하지 않았다';
-- 파기할 대상자만 빠르게 찾는다
CREATE INDEX IF NOT EXISTS exam_participants_unpurged ON exam_participants (session_id) WHERE purged_at IS NULL;
