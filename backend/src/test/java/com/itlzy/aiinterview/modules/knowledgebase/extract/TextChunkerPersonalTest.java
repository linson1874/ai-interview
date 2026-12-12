package com.itlzy.aiinterview.modules.knowledgebase.extract;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TextChunkerPersonalTest {

    @Test
    void shortTextSingleChunkKeepsPage() {
        List<KnowledgeTextChunk> chunks = TextChunker.chunkPlain("灯塔维护周期四十天。", 2, "维护", 800, 100, 0);
        assertEquals(1, chunks.size());
        assertEquals(2, chunks.get(0).pageNo());
        assertEquals("维护", chunks.get(0).sectionTitle());
        assertEquals(0, chunks.get(0).chunkIndex());
    }

    @Test
    void overlapDoesNotDropTail() {
        String text = "甲".repeat(250) + "乙".repeat(250) + "丙尾标记";
        List<KnowledgeTextChunk> chunks = TextChunker.chunkPlain(text, 1, null, 200, 50, 0);
        assertTrue(chunks.size() >= 2);
        assertTrue(chunks.get(chunks.size() - 1).content().contains("丙尾标记"));
        for (int i = 0; i < chunks.size(); i++) {
            assertEquals(i, chunks.get(i).chunkIndex());
        }
    }

    @Test
    void blankReturnsEmpty() {
        assertTrue(TextChunker.chunkPlain("   \n", null, null, 800, 100, 0).isEmpty());
    }
}
