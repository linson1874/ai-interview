package com.itlzy.aiinterview.modules.knowledgebase.extract;

public record KnowledgeTextChunk(
        int chunkIndex,
        String content,
        Integer pageNo,
        String sectionTitle
) {
}
