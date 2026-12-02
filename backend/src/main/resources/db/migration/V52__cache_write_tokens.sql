-- Anthropic 캐시 쓰기 토큰(cache_creation_input_tokens)을 따로 기록한다. 입력 토큰에는 이미 포함돼 있고, 비용 계산이 1.25배로 센다
ALTER TABLE task_gen_calls ADD COLUMN cache_write_input_tokens BIGINT NOT NULL DEFAULT 0;
ALTER TABLE judge_calls ADD COLUMN cache_write_tokens BIGINT NOT NULL DEFAULT 0;
ALTER TABLE agent_runs ADD COLUMN cache_write_input_tokens BIGINT NOT NULL DEFAULT 0;
