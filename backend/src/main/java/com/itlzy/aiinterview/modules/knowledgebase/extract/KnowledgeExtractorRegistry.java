package com.itlzy.aiinterview.modules.knowledgebase.extract;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class KnowledgeExtractorRegistry {

    private final Map<String, KnowledgeDocumentExtractor> extractors;

    public KnowledgeExtractorRegistry(@Value("${kb.document.max-pages:100}") int maxPages,
                                      @Value("${kb.document.min-chars:50}") int minChars) {
        this.extractors = Map.of(
                "PDF", new PdfKnowledgeExtractor(maxPages, minChars),
                "DOCX", new DocxKnowledgeExtractor(minChars),
                "TXT", new PlainTextKnowledgeExtractor("TXT", minChars),
                "MD", new PlainTextKnowledgeExtractor("MD", minChars)
        );
    }

    public KnowledgeDocumentExtractor get(String format) {
        return format == null ? null : extractors.get(format);
    }
}
