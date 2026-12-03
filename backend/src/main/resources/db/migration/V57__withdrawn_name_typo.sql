-- 탈퇴 회원 이름 오타(UNKOWN)를 UNKNOWN 으로 고친다. 데이터만 고치므로 옛 코드와 함께 돌아도 안전하다
-- (옛 코드가 그 사이 새로 탈퇴시키면 UNKOWN 이 다시 생길 수 있으나 표시용 이름이라 영향 없음).
UPDATE users SET name = 'UNKNOWN' WHERE member_status = 'WITHDRAWN' AND name = 'UNKOWN';
