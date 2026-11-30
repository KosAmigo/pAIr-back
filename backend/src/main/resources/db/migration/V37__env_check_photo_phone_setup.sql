-- 환경 점검 사진에 휴대폰 거치 상태(PHONE_SETUP)를 더한다 (2026-11-30).
-- 서버 추론 회차에서 휴대폰 점검(키보드·마우스·두 손 인식)을 통과하지 못한 채 점검 결과를 저장하면,
-- 점검 중 서버가 받은 마지막 휴대폰 사진을 감독관이 볼 수 있게 남긴다. 대상자마다 한 장, 다시 저장하면 덮어쓴다.
ALTER TABLE env_check_photos DROP CONSTRAINT env_check_photos_stage_check;
ALTER TABLE env_check_photos ADD CONSTRAINT env_check_photos_stage_check
    CHECK (stage IN ('EAR_LEFT', 'EAR_RIGHT', 'WRIST', 'PHONE_SETUP'));
COMMENT ON COLUMN env_check_photos.stage IS '단계(EAR_LEFT 왼쪽 귀, EAR_RIGHT 오른쪽 귀, WRIST 손목, PHONE_SETUP 휴대폰 점검 미통과 때의 휴대폰 화면)';
