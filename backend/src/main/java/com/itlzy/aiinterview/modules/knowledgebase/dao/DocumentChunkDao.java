package com.itlzy.aiinterview.modules.knowledgebase.dao;

import com.itlzy.aiinterview.modules.knowledgebase.VectorUtils;
import com.itlzy.aiinterview.modules.knowledgebase.extract.KnowledgeTextChunk;
import lombok.Data;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/** 个人知识库分块唯一出口。检索 SQL 硬过滤 owner_id + document_id，禁止走 KnowledgeSearchDao。 */
@Repository
public class DocumentChunkDao {

    private static final String INSERT = """
            INSERT INTO kb_document_chunk
                (document_id, owner_id, chunk_index, content, page_no, section_title,
                 embedding, embedding_model, create_time, update_time)
            VALUES (?, ?, ?, ?, ?, ?, ?::vector, ?, ?, ?)
            """;

    private static final String SEARCH = """
            SELECT id, document_id, owner_id, chunk_index, content, page_no, section_title,
                   embedding <=> ?::vector AS distance
            FROM kb_document_chunk
            WHERE owner_id = ? AND document_id = ?
            ORDER BY embedding <=> ?::vector
            LIMIT ?
            """;

    private final JdbcTemplate pg;
    private final TransactionTemplate tx;
    private final int topK;
    private final double distanceMax;

    public DocumentChunkDao(JdbcTemplate pgJdbcTemplate,
                            @Qualifier("pgDataSource") DataSource pgDataSource,
                            @Value("${kb.document.search.top-k:5}") int topK,
                            @Value("${kb.document.search.distance-max:0.35}") double distanceMax) {
        this.pg = pgJdbcTemplate;
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(pgDataSource));
        this.topK = topK;
        this.distanceMax = distanceMax;
    }

    public void replaceChunks(long documentId, long ownerId, String embeddingModel,
                              List<KnowledgeTextChunk> chunks, List<float[]> embeddings) {
        if (chunks.size() != embeddings.size()) {
            throw new IllegalArgumentException("chunks/embeddings size mismatch");
        }
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        tx.executeWithoutResult(status -> {
            pg.update("DELETE FROM kb_document_chunk WHERE owner_id = ? AND document_id = ?",
                    ownerId, documentId);
            for (int i = 0; i < chunks.size(); i++) {
                KnowledgeTextChunk c = chunks.get(i);
                float[] vec = embeddings.get(i);
                pg.update(INSERT,
                        documentId,
                        ownerId,
                        c.chunkIndex(),
                        c.content(),
                        c.pageNo(),
                        c.sectionTitle(),
                        VectorUtils.toLiteral(vec),
                        embeddingModel,
                        now,
                        now);
            }
        });
    }

    public void deleteByDocumentId(long ownerId, long documentId) {
        pg.update("DELETE FROM kb_document_chunk WHERE owner_id = ? AND document_id = ?",
                ownerId, documentId);
    }

    public int countByDocumentId(long ownerId, long documentId) {
        Integer n = pg.queryForObject(
                "SELECT COUNT(*) FROM kb_document_chunk WHERE owner_id = ? AND document_id = ?",
                Integer.class, ownerId, documentId);
        return n == null ? 0 : n;
    }

    public List<ChunkHit> search(String queryVector, long ownerId, long documentId) {
        List<ChunkHit> rows = pg.query(SEARCH, (rs, i) -> {
            ChunkHit hit = new ChunkHit();
            hit.setId(rs.getLong("id"));
            hit.setDocumentId(rs.getLong("document_id"));
            hit.setOwnerId(rs.getLong("owner_id"));
            hit.setChunkIndex(rs.getInt("chunk_index"));
            hit.setContent(rs.getString("content"));
            int page = rs.getInt("page_no");
            hit.setPageNo(rs.wasNull() ? null : page);
            hit.setSectionTitle(rs.getString("section_title"));
            hit.setDistance(rs.getDouble("distance"));
            return hit;
        }, queryVector, ownerId, documentId, queryVector, topK);
        return rows.stream().filter(it -> it.getDistance() != null && it.getDistance() <= distanceMax).toList();
    }

    public List<ChunkHit> findByIds(long ownerId, long documentId, Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Long> distinct = ids.stream().distinct().toList();
        String placeholders = String.join(",", Collections.nCopies(distinct.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(ownerId);
        args.add(documentId);
        args.addAll(distinct);
        return pg.query(
                "SELECT id, document_id, owner_id, chunk_index, content, page_no, section_title " +
                        "FROM kb_document_chunk WHERE owner_id = ? AND document_id = ? AND id IN (" + placeholders + ")",
                (rs, i) -> {
                    ChunkHit hit = new ChunkHit();
                    hit.setId(rs.getLong("id"));
                    hit.setDocumentId(rs.getLong("document_id"));
                    hit.setOwnerId(rs.getLong("owner_id"));
                    hit.setChunkIndex(rs.getInt("chunk_index"));
                    hit.setContent(rs.getString("content"));
                    int page = rs.getInt("page_no");
                    hit.setPageNo(rs.wasNull() ? null : page);
                    hit.setSectionTitle(rs.getString("section_title"));
                    return hit;
                },
                args.toArray());
    }

    @Data
    public static class ChunkHit {
        private Long id;
        private Long documentId;
        private Long ownerId;
        private Integer chunkIndex;
        private String content;
        private Integer pageNo;
        private String sectionTitle;
        private Double distance;
    }
}
