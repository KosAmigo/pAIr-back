-- 비개발 채점 RAG 의 자료 조각 임베딩을 저장하는 표를 새 구조로 다시 만든다(2026-11-30).
-- 예전 표(V1)는 (task_file_id, page_no) -> document_pages 외래키가 있어 쪽 번호가 없는 md 자료를 넣을 수 없었고,
-- 내용 해시·임베딩 모델 이름 칸도 없었다. 아무도 쓰지 않은 표라서(0행) 비어 있을 때만 지우고 다시 만든다.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM document_chunks) THEN
        RAISE EXCEPTION 'document_chunks 에 행이 있어 V42 를 적용하지 않습니다. 내용을 확인한 뒤 진행하세요.';
    END IF;
END $$;

DROP TABLE document_chunks;

CREATE TABLE document_chunks (
    chunk_id         BIGSERIAL    PRIMARY KEY,
    task_file_id     BIGINT       NOT NULL REFERENCES task_files (task_file_id),
    chunk_no         INT          NOT NULL,
    label            VARCHAR(30)  NOT NULL,
    page_no          INT          NULL,
    content          TEXT         NOT NULL,
    content_hash     CHAR(64)     NOT NULL,
    embedding_model  VARCHAR(50)  NOT NULL,
    token_count      INT          NULL,
    embedding        VECTOR(1536) NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (task_file_id, chunk_no)
);
-- 벡터 인덱스(HNSW)는 일부러 만들지 않는다. 과제 파일로 먼저 거른 뒤 정확 검색(순차 비교)을 한다.
-- HNSW 에 필터를 걸면 결과가 0개가 될 수 있다(pAIr-docs 기획/기술검증_보고서_정현.md 14번).
-- task_file_id 로 거르는 데는 UNIQUE (task_file_id, chunk_no) 인덱스가 그대로 쓰인다.
COMMENT ON TABLE  document_chunks IS '자료 조각(채점용 RAG 임베딩). 공개 때와 첫 채점 때 채우고, 자료가 바뀌면 해시가 달라져 다시 채운다';
COMMENT ON COLUMN document_chunks.chunk_id IS '조각 ID';
COMMENT ON COLUMN document_chunks.task_file_id IS '과제 파일 ID';
COMMENT ON COLUMN document_chunks.chunk_no IS '파일 안 조각 순서(0부터)';
COMMENT ON COLUMN document_chunks.label IS '조각 이름("3쪽", "부분 2")';
COMMENT ON COLUMN document_chunks.page_no IS '쪽 번호(PDF 쪽 단위 조각만, 아니면 비움)';
COMMENT ON COLUMN document_chunks.content IS '조각 내용';
COMMENT ON COLUMN document_chunks.content_hash IS '내용 SHA-256(16진 64자). 자료가 바뀌었는지 비교';
COMMENT ON COLUMN document_chunks.embedding_model IS '임베딩 모델 이름. 모델이 바뀌면 다시 채운다';
COMMENT ON COLUMN document_chunks.token_count IS '토큰 수(API 가 조각별로 주지 않아 비워 둘 수 있음)';
COMMENT ON COLUMN document_chunks.embedding IS '임베딩 벡터(1536차원, text-embedding-3-small)';
COMMENT ON COLUMN document_chunks.created_at IS '만든 시각';
