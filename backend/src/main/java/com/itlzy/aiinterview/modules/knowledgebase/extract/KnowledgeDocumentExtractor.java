package com.itlzy.aiinterview.modules.knowledgebase.extract;

import java.io.InputStream;
import java.util.List;

public interface KnowledgeDocumentExtractor {

    String format();

    List<KnowledgeTextChunk> extract(InputStream input, int chunkSize, int overlap) throws KnowledgeExtractException;
}
