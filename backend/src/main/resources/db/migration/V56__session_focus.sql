-- 회차 만들 때 고른 중점(BALANCE/VERIFY/DECOMPOSE/JUDGE/DELIVER). 직접 골라 만든 회차는 비어 있다.
-- 널 허용 새 열만 추가라 옛 코드와 함께 돌아도 안전하다.
ALTER TABLE exam_sessions ADD COLUMN focus VARCHAR(16);
COMMENT ON COLUMN exam_sessions.focus IS '빠른 구성에서 고른 중점 (없으면 NULL)';
