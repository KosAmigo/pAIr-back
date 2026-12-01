-- 같은 문제를 언어를 골라 푼다 (2026-12-01). 다른 언어판도 파일·채점을 따로 가진 과제 한 행이고, 기준 과제를 가리킨다.
-- 실전 복사본의 parent_task_id 와는 다른 관계다.
ALTER TABLE tasks ADD COLUMN base_task_id BIGINT REFERENCES tasks (task_id) CHECK (base_task_id <> task_id);
COMMENT ON COLUMN tasks.base_task_id IS '다른 언어판의 기준 과제 ID (기준 과제와 일반 과제는 NULL)';
