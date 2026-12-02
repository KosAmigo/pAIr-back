-- 탈퇴 회원의 응시 기록 파기 표시(WithdrawnRecordPurgeService). 컬럼·인덱스 추가만 해서 옛 코드도 그대로 돈다
ALTER TABLE users ADD COLUMN IF NOT EXISTS records_purged_at TIMESTAMPTZ;
COMMENT ON COLUMN users.records_purged_at IS '탈퇴 뒤 보관 기간이 지나 응시 기록의 내용을 비운 시각. 비어 있으면 아직 파기하지 않았다';
-- 파기할 회원만 빠르게 찾는다(탈퇴했고 아직 파기하지 않은 회원)
CREATE INDEX IF NOT EXISTS users_withdrawn_unpurged ON users (deleted_at) WHERE member_status = 'WITHDRAWN' AND records_purged_at IS NULL;
