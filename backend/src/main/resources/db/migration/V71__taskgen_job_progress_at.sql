-- 과제 생성 작업의 마지막 진행 시각. 단계가 바뀔 때마다 갱신한다(heartbeat 는 서버가 살아 있다는 신호라 멈춘 단계도 계속 갱신돼서 무응답 판정에 못 쓴다)
-- nullable 한 칸 추가라 옛 코드와 같이 동작한다. 옛 작업은 NULL 이고, 응답에서는 started_at 으로 대신한다
ALTER TABLE task_gen_jobs ADD COLUMN progress_at TIMESTAMPTZ;

COMMENT ON COLUMN task_gen_jobs.progress_at IS '마지막으로 단계가 바뀐(또는 작업을 집은) 시각. 15분 넘게 그대로면 화면이 응답 없음으로 표시한다';
