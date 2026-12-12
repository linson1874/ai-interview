package com.itlzy.aiinterview.modules.knowledgebase;

import com.itlzy.aiinterview.modules.knowledgebase.dao.DocumentChunkDao;
import com.itlzy.aiinterview.modules.knowledgebase.extract.KnowledgeTextChunk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 合同08 KBP-08 / 合同17 QA-04：个人资料 golden 检索基线（付费 embed，手动跑）。
 * 合成语料，不使用真实简历。写入 docs/eval/kb-personal-baseline.md 与 kb-assistant-baseline.md。
 */
@SpringBootTest
class PersonalKbGoldenBaselineTest {

    private static final long OWNER = 93001L;
    private static final long DOC_A = 93011L;
    private static final long DOC_B = 93012L;
    private static final String MODEL = "text-embedding-v4";

    private static final KnowledgeTextChunk CHUNK_A0 = new KnowledgeTextChunk(
            0, "青屿灯塔位于虚构的东礁群，维护周期是每40天一次。本资料唯一标记 A-7Q4K。", 2, "灯塔维护");
    private static final KnowledgeTextChunk CHUNK_A1 = new KnowledgeTextChunk(
            1, "灯塔备用燃油必须在风暴季前完成盘点，并记录在青屿值守手册。", 2, "燃油盘点");
    private static final KnowledgeTextChunk CHUNK_B0 = new KnowledgeTextChunk(
            0, "风筝节冠军奖品是虚构银质徽章。本资料唯一标记 B-2M9P。活动在青湾沙滩举行。", null, "风筝节");

    private static final String[][] GOLDENS = {
            {"青屿灯塔的维护周期是多少天？", "每40天", "A0"},
            {"资料唯一标记 A-7Q4K 出现在哪段？", "A-7Q4K", "A0"},
            {"灯塔备用燃油应在什么时候盘点？", "风暴季前", "A1"},
            {"青屿灯塔位于哪里？", "东礁群", "A0"},
            {"青屿值守手册和燃油盘点有什么关系？", "值守手册", "A1"},
    };

    @Autowired
    private EmbeddingModel embeddingModel;
    @Autowired
    private DocumentChunkDao chunkDao;
    @Autowired
    private JdbcTemplate pgJdbcTemplate;
    @Value("${kb.document.search.top-k:5}")
    private int topK;
    @Value("${kb.document.search.distance-max:0.35}")
    private double distanceMax;

    @AfterEach
    void clean() {
        pgJdbcTemplate.update("DELETE FROM kb_document_chunk WHERE document_id IN (?, ?) OR owner_id = ?",
                DOC_A, DOC_B, OWNER);
    }

    @Test
    void personalGoldenQueriesWriteBaseline() throws Exception {
        chunkDao.replaceChunks(DOC_A, OWNER, MODEL,
                List.of(CHUNK_A0, CHUNK_A1),
                List.of(embeddingModel.embed(CHUNK_A0.content()), embeddingModel.embed(CHUNK_A1.content())));
        chunkDao.replaceChunks(DOC_B, OWNER, MODEL,
                List.of(CHUNK_B0),
                List.of(embeddingModel.embed(CHUNK_B0.content())));

        int hit = 0;
        int crossDoc = 0;
        StringBuilder personal = new StringBuilder();
        personal.append("# 个人知识库检索基线 ").append(LocalDate.now()).append('\n');
        personal.append("- 合同：08增补 KBP-08 / 17 QA-04\n");
        personal.append("- 模型：").append(MODEL).append(" / topK=").append(topK)
                .append(" / distance-max=").append(distanceMax).append('\n');
        personal.append("- 语料：合成灯塔手册(DOC_A) + 风筝节(DOC_B)，无真实简历\n");
        personal.append("- 检索：DocumentChunkDao，SQL 固定 owner_id + document_id\n\n");

        for (String[] g : GOLDENS) {
            float[] vec = embeddingModel.embed(g[0]);
            List<DocumentChunkDao.ChunkHit> hits = chunkDao.search(VectorUtils.toLiteral(vec), OWNER, DOC_A);
            boolean matched = hits.stream().anyMatch(it -> it.getContent().contains(g[1]));
            if (matched) {
                hit++;
            }
            boolean leaked = hits.stream().anyMatch(it -> it.getDocumentId() == null
                    || it.getDocumentId() != DOC_A
                    || it.getContent().contains("B-2M9P")
                    || it.getContent().contains("银质徽章"));
            if (leaked) {
                crossDoc++;
            }
            personal.append("### Q: ").append(g[0]).append('\n');
            personal.append("- 期望分块：DOC_A / ").append(g[2]).append(" 含「").append(g[1]).append("」\n");
            personal.append("- 结果：").append(matched ? "HIT" : "MISS")
                    .append(leaked ? " / CROSS-DOC" : "").append('\n');
            if (hits.isEmpty()) {
                personal.append("- 实际 topK：空（被 distance-max 裁掉）\n\n");
                continue;
            }
            personal.append("- 实际 topK：\n");
            for (int i = 0; i < hits.size(); i++) {
                DocumentChunkDao.ChunkHit it = hits.get(i);
                personal.append("  ").append(i + 1).append(". id=").append(it.getId())
                        .append(" doc=").append(it.getDocumentId())
                        .append(" page=").append(it.getPageNo())
                        .append(" d=").append(String.format("%.4f", it.getDistance()))
                        .append(" excerpt=").append(abbrev(it.getContent(), 80)).append('\n');
            }
            personal.append('\n');
        }

        List<DocumentChunkDao.ChunkHit> kiteOnA = chunkDao.search(
                VectorUtils.toLiteral(embeddingModel.embed("风筝节冠军奖品是什么？资料编号 B-2M9P")),
                OWNER, DOC_A);
        boolean kiteLeak = kiteOnA.stream().anyMatch(it -> it.getContent().contains("B-2M9P")
                || it.getContent().contains("银质徽章"));
        if (kiteLeak) {
            crossDoc++;
        }

        personal.append("## 汇总\n");
        personal.append("- 命中：").append(hit).append('/').append(GOLDENS.length).append('\n');
        personal.append("- 跨文档命中：").append(crossDoc).append("（问 A 库不得出现 B 语料）\n");
        personal.append("- 无关问（风筝节/B-2M9P → DOC_A）：")
                .append(kiteLeak ? "LEAK" : "隔离通过，命中 ").append(kiteOnA.size()).append(" 条且不含 B 标记\n");

        String assistant = personal.toString()
                + "\n## 合同17 说明\n"
                + "- 本文件与 kb-personal-baseline.md 同源评测：个人 Ask 检索出口即 DocumentChunkDao.search(owner, documentId)。\n"
                + "- sources 由服务端按校验后的 chunkId 组装，不信任模型页码/文件名；本基线只评检索层。\n"
                + "- 无命中路径不调用 chat，见 KnowledgeAskPersonalGuardTest。\n";

        Path personalFile = Path.of("../docs/eval/kb-personal-baseline.md");
        Path assistantFile = Path.of("../docs/eval/kb-assistant-baseline.md");
        Files.createDirectories(personalFile.getParent());
        Files.writeString(personalFile, personal.toString());
        Files.writeString(assistantFile, assistant);

        assertTrue(hit >= 4, "个人库 golden 命中不足 4/5，实际=" + hit);
        assertTrue(crossDoc == 0, "个人库检索跨文档泄漏 crossDoc=" + crossDoc);
    }

    private static String abbrev(String s, int max) {
        if (s == null) {
            return "";
        }
        String one = s.replaceAll("[\\r\\n]+", " ");
        return one.length() <= max ? one : one.substring(0, max) + "…";
    }
}
