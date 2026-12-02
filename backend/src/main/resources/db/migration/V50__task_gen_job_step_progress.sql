-- 한 단계 안전 변경: null 허용 새 칸만 더한다(옛 코드는 이 칸을 모른 채 그대로 동작). 다음 단계 없음
ALTER TABLE task_gen_jobs ADD COLUMN step_key varchar(20);
ALTER TABLE task_gen_jobs ADD COLUMN attempt integer;
ALTER TABLE task_gen_jobs ADD COLUMN step_detail varchar(100);
ALTER TABLE task_gen_jobs ADD COLUMN redo_keys varchar(200);
