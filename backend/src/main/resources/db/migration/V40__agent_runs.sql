-- AI 에이전트 실행 기록. 에이전트 한 번 = agent_runs 한 행, 도구 호출·모델 호출 = agent_steps 여러 행
CREATE TABLE agent_runs (
    run_id              BIGSERIAL PRIMARY KEY,
    agent_name          VARCHAR(100) NOT NULL,
    model               VARCHAR(100) NOT NULL,
    input_text          TEXT,
    status              VARCHAR(20)  NOT NULL CHECK (status IN ('RUNNING', 'DECIDED', 'UNDECIDED', 'ERROR')),
    verdict             TEXT,
    reason              TEXT,
    step_count          INT          NOT NULL DEFAULT 0,
    tool_call_count     INT          NOT NULL DEFAULT 0,
    input_tokens        BIGINT       NOT NULL DEFAULT 0,
    output_tokens       BIGINT       NOT NULL DEFAULT 0,
    cached_input_tokens BIGINT       NOT NULL DEFAULT 0,
    started_at          TIMESTAMPTZ  NOT NULL,
    finished_at         TIMESTAMPTZ
);

CREATE TABLE agent_steps (
    step_id        BIGSERIAL PRIMARY KEY,
    run_id         BIGINT       NOT NULL REFERENCES agent_runs (run_id),
    step_no        INT          NOT NULL,
    tool_name      VARCHAR(100),
    tool_input     TEXT,
    output_summary TEXT,
    is_error       BOOLEAN      NOT NULL DEFAULT FALSE,
    input_tokens   BIGINT       NOT NULL DEFAULT 0,
    output_tokens  BIGINT       NOT NULL DEFAULT 0,
    model_ms       BIGINT       NOT NULL DEFAULT 0,
    tool_ms        BIGINT       NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_agent_runs_agent ON agent_runs (agent_name, started_at DESC);
CREATE INDEX idx_agent_steps_run ON agent_steps (run_id, step_id);

COMMENT ON TABLE agent_runs IS 'AI 에이전트 실행 한 번 (판정·예산·토큰)';
COMMENT ON TABLE agent_steps IS 'AI 에이전트 단계: 도구 호출 하나 또는 글만 낸 모델 호출 하나. 토큰은 모델 호출의 첫 행에만';
