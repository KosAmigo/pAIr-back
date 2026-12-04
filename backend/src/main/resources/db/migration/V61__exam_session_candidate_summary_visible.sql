-- 실전 응시자 본인에게 강점 요약을 보여 줄지(기업이 회차마다 켠다). NULL 은 false(보이지 않음)로 본다.
ALTER TABLE exam_sessions ADD COLUMN candidate_summary_visible BOOLEAN;
