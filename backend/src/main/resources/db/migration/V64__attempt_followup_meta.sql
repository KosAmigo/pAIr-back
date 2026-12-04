-- 응시별 후속 질문의 종류, 가리킨 턴, 인용(followup_meta)과 생성 비용(모델, 토큰). 모두 nullable 이라 옛 코드와 새 코드가 같은 스키마에서 돈다.
ALTER TABLE attempts
    ADD COLUMN followup_meta JSONB,
    ADD COLUMN followup_gen_model VARCHAR(50),
    ADD COLUMN followup_gen_input_tokens INTEGER,
    ADD COLUMN followup_gen_output_tokens INTEGER;

COMMENT ON COLUMN attempts.followup_meta IS '후속 질문 목록과 같은 순서의 [{kind, turn, quote, generated}]. 없으면 옛 응시나 고정 질문';
COMMENT ON COLUMN attempts.followup_gen_model IS '후속 질문을 대화에서 뽑은 모델(호출하지 않았으면 null)';
COMMENT ON COLUMN attempts.followup_gen_input_tokens IS '후속 질문 생성 입력 토큰';
COMMENT ON COLUMN attempts.followup_gen_output_tokens IS '후속 질문 생성 출력 토큰';
