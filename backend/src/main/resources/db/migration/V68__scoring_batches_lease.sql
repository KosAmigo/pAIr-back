-- 배치 채점 개선: 행 잠금 대신 짧은 임대(lease_until)로 작업을 잡고, 응시 여러 건의 요청을 대기열(outbox)에 모아 한 배치로 보낸다.
-- 모두 NULL 허용 열 추가라 이전 코드와 같이 동작한다(이전 코드는 이 열을 읽고 쓰지 않는다).
ALTER TABLE scoring_batches ADD COLUMN lease_until TIMESTAMPTZ;
ALTER TABLE scoring_batches ADD COLUMN outbox TEXT;
ALTER TABLE scoring_batches ADD COLUMN outbox_at TIMESTAMPTZ;
-- 임대를 잡을 때마다 올린다. 늦게 끝난 서버의 저장은 번호가 달라 거부된다(이전 코드는 이 열을 쓰지 않아 0 그대로)
ALTER TABLE scoring_batches ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
COMMENT ON COLUMN scoring_batches.lease_until IS '이 시각까지 한 서버가 이 작업을 처리 중(임대). 지나면 다른 서버가 이어받는다';
COMMENT ON COLUMN scoring_batches.outbox IS '아직 배치로 보내지 않은 요청(JSON). 모아 한 배치로 보낸 뒤 비운다';
COMMENT ON COLUMN scoring_batches.outbox_at IS '대기열에 처음 넣은 시각(모으는 시간 계산)';
