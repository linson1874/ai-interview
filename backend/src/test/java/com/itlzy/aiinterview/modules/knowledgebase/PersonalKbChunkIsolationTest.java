package com.itlzy.aiinterview.modules.knowledgebase;

import com.itlzy.aiinterview.modules.knowledgebase.dao.DocumentChunkDao;
import com.itlzy.aiinterview.modules.knowledgebase.extract.KnowledgeTextChunk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 个人分块：owner_id+document_id 双过滤；跨文档 0；删除后不可检索。不碰 kb_question。 */
@SpringBootTest
class PersonalKbChunkIsolationTest {

    private static final long OWNER_A = 91001L;
    private static final long OWNER_B = 91002L;
    private static final long DOC_A = 91011L;
    private static final long DOC_B = 91012L;

    @Autowired
    private DocumentChunkDao chunkDao;
    @Autowired
    private JdbcTemplate pgJdbcTemplate;

    @AfterEach
    void clean() {
        pgJdbcTemplate.update("DELETE FROM kb_document_chunk WHERE document_id IN (?, ?) OR owner_id IN (?, ?)",
                DOC_A, DOC_B, OWNER_A, OWNER_B);
    }

    @Test
    void searchNeverLeaksOtherOwnerOrDocument() {
        float[] vecA = unit(0);
        float[] vecB = unit(1);
        chunkDao.replaceChunks(DOC_A, OWNER_A, "text-embedding-v4",
                List.of(new KnowledgeTextChunk(0, "青屿灯塔维护周期每40天一次 A-7Q4K", 2, "灯塔")),
                List.of(vecA));
        chunkDao.replaceChunks(DOC_B, OWNER_B, "text-embedding-v4",
                List.of(new KnowledgeTextChunk(0, "风筝节冠军奖品是虚构银质徽章 B-2M9P", null, "风筝节")),
                List.of(vecB));

        List<DocumentChunkDao.ChunkHit> hitsA = chunkDao.search(VectorUtils.toLiteral(vecA), OWNER_A, DOC_A);
        assertEquals(1, hitsA.size());
        assertEquals(OWNER_A, hitsA.get(0).getOwnerId());
        assertEquals(DOC_A, hitsA.get(0).getDocumentId());
        assertTrue(hitsA.get(0).getContent().contains("A-7Q4K"));
        assertEquals(2, hitsA.get(0).getPageNo());

        List<DocumentChunkDao.ChunkHit> crossOwner = chunkDao.search(VectorUtils.toLiteral(vecA), OWNER_B, DOC_A);
        assertTrue(crossOwner.isEmpty(), "他人 owner 不得命中");

        List<DocumentChunkDao.ChunkHit> crossDoc = chunkDao.search(VectorUtils.toLiteral(vecB), OWNER_A, DOC_A);
        assertTrue(crossDoc.isEmpty(), "同用户换库不得命中另一份资料");

        chunkDao.deleteByDocumentId(OWNER_A, DOC_A);
        assertEquals(0, chunkDao.countByDocumentId(OWNER_A, DOC_A));
        assertTrue(chunkDao.search(VectorUtils.toLiteral(vecA), OWNER_A, DOC_A).isEmpty());
        assertEquals(1, chunkDao.countByDocumentId(OWNER_B, DOC_B), "删除 A 不得误清 B");
    }

    @Test
    void findByIdsAlsoRequiresOwnerAndDocument() {
        float[] vec = unit(2);
        chunkDao.replaceChunks(DOC_A, OWNER_A, "text-embedding-v4",
                List.of(new KnowledgeTextChunk(0, "仅属于A", 1, null)),
                List.of(vec));
        Long id = pgJdbcTemplate.queryForObject(
                "SELECT id FROM kb_document_chunk WHERE owner_id=? AND document_id=? LIMIT 1",
                Long.class, OWNER_A, DOC_A);
        assertNotNull(id);
        assertTrue(chunkDao.findByIds(OWNER_B, DOC_A, List.of(id)).isEmpty());
        assertTrue(chunkDao.findByIds(OWNER_A, DOC_B, List.of(id)).isEmpty());
        assertEquals(1, chunkDao.findByIds(OWNER_A, DOC_A, List.of(id)).size());
    }

    private static float[] unit(int hot) {
        float[] v = new float[1024];
        v[hot] = 1f;
        return v;
    }
}
