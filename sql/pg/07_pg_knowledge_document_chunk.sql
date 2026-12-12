-- =============================================================
-- sql/pg/07_pg_knowledge_document_chunk.sql — 个人知识库分块
-- 引擎: PostgreSQL + pgvector（ai-pgvector, 端口5433）
-- 执行: cat sql/pg/07_pg_knowledge_document_chunk.sql | docker exec -i ai-pgvector psql -U postgres -d ai_knowledge
-- 与 kb_question 分表；个人检索出口为 DocumentChunkDao，禁混用 KnowledgeSearchDao
-- =============================================================

CREATE TABLE IF NOT EXISTS kb_document_chunk (
    id              bigserial    PRIMARY KEY,
    document_id     bigint       NOT NULL,
    owner_id        bigint       NOT NULL,
    chunk_index     int          NOT NULL,
    content         text         NOT NULL,
    page_no         int,
    section_title   varchar(255),
    embedding       vector(1024) NOT NULL,
    embedding_model varchar(64)  NOT NULL,
    create_time     timestamp    NOT NULL DEFAULT now(),
    update_time     timestamp    NOT NULL DEFAULT now(),
    CONSTRAINT uq_kb_doc_chunk UNIQUE (document_id, chunk_index)
);

COMMENT ON TABLE  kb_document_chunk IS '个人知识库文档分块+向量；检索必须同时过滤 owner_id 与 document_id';
COMMENT ON COLUMN kb_document_chunk.embedding IS '1024维，与合同08 embedding 模型锁死，禁混存';
COMMENT ON COLUMN kb_document_chunk.page_no IS 'PDF 真实页码；DOCX/TXT/MD 可空';
COMMENT ON COLUMN kb_document_chunk.section_title IS 'DOCX/Markdown 标题；纯文本可空';

CREATE INDEX IF NOT EXISTS idx_kb_doc_chunk_owner_doc
    ON kb_document_chunk (owner_id, document_id);

-- 复用 kb_touch_update（05 已建）；若库是空的则兜底创建
CREATE OR REPLACE FUNCTION kb_touch_update() RETURNS trigger AS $$
BEGIN
    NEW.update_time := now();
    RETURN NEW;
END $$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_kb_doc_chunk_touch ON kb_document_chunk;
CREATE TRIGGER trg_kb_doc_chunk_touch BEFORE UPDATE ON kb_document_chunk
    FOR EACH ROW EXECUTE FUNCTION kb_touch_update();

-- 检索模板（DocumentChunkDao 唯一出口）：
--   SELECT id, document_id, owner_id, chunk_index, content, page_no, section_title,
--          embedding <=> $1::vector AS distance
--   FROM kb_document_chunk
--   WHERE owner_id = $2 AND document_id = $3
--   ORDER BY embedding <=> $1::vector
--   LIMIT $4;
-- distance-max 在 DAO Java 侧裁剪。本期不建 HNSW。
