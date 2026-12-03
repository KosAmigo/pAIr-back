-- 회원가입 때 동의한 이용약관·개인정보 처리방침의 버전과 시각. 문구와 버전은 프런트(src/legal/legalText.ts)가 관리하고 여기는 그대로 저장한다.
-- 약관이 바뀌어 다시 동의받으면 줄이 하나 더 쌓인다(이력). 새 테이블만 추가라 옛 코드와 함께 돌아도 안전하다.
CREATE TABLE user_consents (
    consent_id      BIGSERIAL    PRIMARY KEY,
    user_id         BIGINT       NOT NULL REFERENCES users (user_id),
    terms_version   VARCHAR(20)  NOT NULL,
    privacy_version VARCHAR(20)  NOT NULL,
    agreed_at       TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_user_consents_user ON user_consents (user_id);
COMMENT ON TABLE user_consents IS '회원가입 때 동의한 이용약관·개인정보 처리방침 버전과 시각';

-- 기업 도입 문의 때 동의한 개인정보 처리방침 버전(동의 시각은 created_at). 널 허용 새 열이라 옛 코드와 함께 돌아도 안전하다
ALTER TABLE company_inquiries ADD COLUMN privacy_version VARCHAR(20);
COMMENT ON COLUMN company_inquiries.privacy_version IS '문의할 때 동의한 개인정보 처리방침 버전(이 열 전 문의는 비어 있음)';
