-- 과제 별점: 채점까지 끝낸 일반 회원이 과제(언어판이면 기준 과제)마다 1~5점 하나를 준다. 새 표만 추가라 옛 코드와 함께 돌아도 안전하다.
CREATE TABLE task_stars (
    user_id    BIGINT      NOT NULL REFERENCES users (user_id),
    task_id    BIGINT      NOT NULL REFERENCES tasks (task_id),
    stars      SMALLINT    NOT NULL CHECK (stars BETWEEN 1 AND 5),
    attempt_id BIGINT      NOT NULL REFERENCES attempts (attempt_id),
    score      SMALLINT    NOT NULL CHECK (score BETWEEN 0 AND 100),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (user_id, task_id)
);
CREATE INDEX idx_task_stars_task ON task_stars (task_id);
COMMENT ON TABLE  task_stars IS '과제 별점(사용자·과제당 하나)';
COMMENT ON COLUMN task_stars.task_id IS '과제 ID: 언어판이면 기준 과제';
COMMENT ON COLUMN task_stars.stars IS '별점 1~5';
COMMENT ON COLUMN task_stars.attempt_id IS '별점을 준 응시';
COMMENT ON COLUMN task_stars.score IS '그 응시의 점수(0~100, 반올림): 팝업의 점수 구간 기준';
