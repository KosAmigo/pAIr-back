-- 자가진단 MMR·티어 (pAIr-docs 기획/자가진단_MMR_티어_기획안.md). 컬럼·테이블 추가만 한다(팀 공용 RDS).
-- 처음에 V37 로 만들었으나 공용 RDS 에 다른 V37 이 먼저 적용되어 있어 V38 로 옮겼다. 그 V37 이 같은 이름의 칸·테이블을
-- 이미 만들었을 수 있으므로 모두 "없을 때만" 만든다(IF NOT EXISTS).

-- 닉네임: 기존 회원은 비어 있고, 랭킹 참여 전에 정한다. nickname_key 는 대소문자를 무시한 중복 검사용(소문자)이다.
-- 탈퇴하면 둘 다 비워 다른 사람이 쓸 수 있게 한다.
ALTER TABLE users ADD COLUMN IF NOT EXISTS nickname VARCHAR(12) NULL;
ALTER TABLE users ADD COLUMN IF NOT EXISTS nickname_key VARCHAR(12) NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uq_users_nickname_key ON users (nickname_key);
-- 랭킹 공개 동의(마이페이지). 기본 비공개
ALTER TABLE users ADD COLUMN IF NOT EXISTS ranking_public BOOLEAN NOT NULL DEFAULT FALSE;

-- 과제 하나의 첫 응시 누적값. 과제 화면의 평균 점수(score_sum / scored_count)·사람 수와 Elo 상대값(rating)
CREATE TABLE IF NOT EXISTS task_ratings (
    task_id        BIGINT           PRIMARY KEY REFERENCES tasks (task_id),
    scored_count   INT              NOT NULL DEFAULT 0,
    score_sum      DOUBLE PRECISION NOT NULL DEFAULT 0,
    taker_mmr_sum  DOUBLE PRECISION NOT NULL DEFAULT 0,
    rating         DOUBLE PRECISION NOT NULL,
    updated_at     TIMESTAMPTZ      NOT NULL
);

-- 사용자 하나의 현재 MMR. season_id 는 마지막으로 반영한 시즌(시즌이 바뀌면 반쯤 초기화한다)
CREATE TABLE IF NOT EXISTS user_ratings (
    user_id             BIGINT           PRIMARY KEY REFERENCES users (user_id),
    mmr                 DOUBLE PRECISION NOT NULL,
    rated_count         INT              NOT NULL DEFAULT 0,
    season_id           INT              NOT NULL,
    season_rated_count  INT              NOT NULL DEFAULT 0,
    updated_at          TIMESTAMPTZ      NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_user_ratings_mmr ON user_ratings (mmr DESC);

-- MMR 에 반영한 응시 하나(추가만 한다). attempt_id 유일: 채점 재시도·다시 채우기에도 한 번만 반영한다.
-- type 은 지금 FIRST_ATTEMPT 만 쓴다(나중에 REVIEW_BONUS 등).
CREATE TABLE IF NOT EXISTS rating_events (
    event_id            BIGSERIAL        PRIMARY KEY,
    attempt_id          BIGINT           NOT NULL REFERENCES attempts (attempt_id),
    type                VARCHAR(20)      NOT NULL,
    user_id             BIGINT           NOT NULL REFERENCES users (user_id),
    task_id             BIGINT           NOT NULL REFERENCES tasks (task_id),
    season_id           INT              NOT NULL,
    score               DOUBLE PRECISION NOT NULL,
    expected            DOUBLE PRECISION NOT NULL,
    k                   DOUBLE PRECISION NOT NULL,
    user_mmr_before     DOUBLE PRECISION NOT NULL,
    user_mmr_after      DOUBLE PRECISION NOT NULL,
    task_rating_before  DOUBLE PRECISION NOT NULL,
    scored_at           TIMESTAMPTZ      NOT NULL,
    created_at          TIMESTAMPTZ      NOT NULL,
    CONSTRAINT uq_rating_events_attempt UNIQUE (attempt_id)
);
CREATE INDEX IF NOT EXISTS idx_rating_events_user ON rating_events (user_id, scored_at);
CREATE INDEX IF NOT EXISTS idx_rating_events_task ON rating_events (task_id);

-- 티어 경계값(하루 1회 계산). 티어별 최저 MMR 을 JSON 으로 둔다
CREATE TABLE IF NOT EXISTS tier_cutoffs (
    cutoff_id    BIGSERIAL   PRIMARY KEY,
    season_id    INT         NOT NULL,
    population   INT         NOT NULL,
    cutoffs      TEXT        NOT NULL,
    computed_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_tier_cutoffs_season ON tier_cutoffs (season_id, computed_at DESC);

-- 끝난 시즌의 사용자별 결과(보상 지급 기준)
CREATE TABLE IF NOT EXISTS season_results (
    season_id    INT              NOT NULL,
    user_id      BIGINT           NOT NULL REFERENCES users (user_id),
    mmr          DOUBLE PRECISION NOT NULL,
    tier         VARCHAR(20)      NULL,
    rank_no      INT              NULL,
    rated_count  INT              NOT NULL,
    created_at   TIMESTAMPTZ      NOT NULL,
    PRIMARY KEY (season_id, user_id)
);
