package com.itlzy.aiinterview.modules.knowledgebase.extract;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 个人知识库提取器：格式/空文/伪 PDF/切块，不走共享题库。 */
class KnowledgeExtractorPersonalTest {

    @Test
    void txtExtractsAndKeepsContent() throws Exception {
        PlainTextKnowledgeExtractor extractor = new PlainTextKnowledgeExtractor("TXT", 10);
        String body = "青屿灯塔的维护周期是每 40 天一次。灯塔位于虚构的东礁群。";
        List<KnowledgeTextChunk> chunks = extractor.extract(
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)), 800, 100);
        assertFalse(chunks.isEmpty());
        assertTrue(chunks.get(0).content().contains("40 天"));
        assertNull(chunks.get(0).pageNo());
    }

    @Test
    void markdownKeepsSectionTitle() throws Exception {
        PlainTextKnowledgeExtractor extractor = new PlainTextKnowledgeExtractor("MD", 10);
        String md = "# 风筝节\n冠军奖品是虚构银质徽章。\n";
        List<KnowledgeTextChunk> chunks = extractor.extract(
                new ByteArrayInputStream(md.getBytes(StandardCharsets.UTF_8)), 800, 100);
        assertFalse(chunks.isEmpty());
        assertEquals("风筝节", chunks.get(0).sectionTitle());
        assertTrue(chunks.stream().anyMatch(c -> c.content().contains("银质徽章")));
    }

    @Test
    void shortTextRejected() {
        PlainTextKnowledgeExtractor extractor = new PlainTextKnowledgeExtractor("TXT", 50);
        KnowledgeExtractException ex = assertThrows(KnowledgeExtractException.class, () ->
                extractor.extract(new ByteArrayInputStream("太短".getBytes(StandardCharsets.UTF_8)), 800, 100));
        assertEquals("KB_EMPTY_TEXT", ex.getErrorCode());
    }

    @Test
    void fakePdfMagicRejected() {
        PdfKnowledgeExtractor extractor = new PdfKnowledgeExtractor(100, 50);
        byte[] fake = "not-a-pdf".getBytes(StandardCharsets.UTF_8);
        KnowledgeExtractException ex = assertThrows(KnowledgeExtractException.class, () ->
                extractor.extract(new ByteArrayInputStream(fake), 800, 100));
        assertEquals("KB_FILE_INVALID", ex.getErrorCode());
    }

    @Test
    void registryHasFourFormats() {
        KnowledgeExtractorRegistry registry = new KnowledgeExtractorRegistry(100, 50);
        assertNotNull(registry.get("PDF"));
        assertNotNull(registry.get("DOCX"));
        assertNotNull(registry.get("TXT"));
        assertNotNull(registry.get("MD"));
        assertNull(registry.get("DOC"));
    }
}
