package com.itlzy.aiinterview.modules.knowledgebase.extract;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

public class PdfKnowledgeExtractor implements KnowledgeDocumentExtractor {

    private final int maxPages;
    private final int minChars;

    public PdfKnowledgeExtractor(int maxPages, int minChars) {
        this.maxPages = maxPages;
        this.minChars = minChars;
    }

    @Override
    public String format() {
        return "PDF";
    }

    @Override
    public List<KnowledgeTextChunk> extract(InputStream input, int chunkSize, int overlap) throws KnowledgeExtractException {
        byte[] bytes;
        try {
            bytes = input.readAllBytes();
        } catch (IOException e) {
            throw new KnowledgeExtractException("KB_FILE_INVALID", "读取文件失败");
        }
        if (bytes.length < 4 || bytes[0] != '%' || bytes[1] != 'P' || bytes[2] != 'D' || bytes[3] != 'F') {
            throw new KnowledgeExtractException("KB_FILE_INVALID", "不是有效的PDF文件");
        }

        try (PDDocument doc = Loader.loadPDF(bytes)) {
            if (doc.isEncrypted()) {
                throw new KnowledgeExtractException("KB_FILE_ENCRYPTED", "PDF已加密，无法解析");
            }
            int pageCount = doc.getNumberOfPages();
            if (pageCount > maxPages) {
                throw new KnowledgeExtractException("KB_PAGE_LIMIT", "PDF页数超过限制（最多" + maxPages + "页）");
            }
            PDFTextStripper stripper = new PDFTextStripper();
            List<KnowledgeTextChunk> chunks = new ArrayList<>();
            int nextIndex = 0;
            long totalChars = 0;
            for (int page = 1; page <= pageCount; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String text = stripper.getText(doc);
                if (text == null) {
                    continue;
                }
                text = Normalizer.normalize(text, Normalizer.Form.NFC)
                        .replaceAll("[\\u00A0]+", " ")
                        .replaceAll("[ \\t\\x0B\\f]+", " ")
                        .trim();
                totalChars += text.length();
                List<KnowledgeTextChunk> pageChunks = TextChunker.chunkPlain(text, page, null, chunkSize, overlap, nextIndex);
                chunks.addAll(pageChunks);
                nextIndex += pageChunks.size();
            }
            if (totalChars < minChars || chunks.isEmpty()) {
                throw new KnowledgeExtractException("KB_EMPTY_TEXT", "未能提取到足够文本（可能是扫描版PDF）");
            }
            return chunks;
        } catch (KnowledgeExtractException e) {
            throw e;
        } catch (IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().contains("CHUNK_OVERFLOW")) {
                throw new KnowledgeExtractException("KB_PARSE_FAILED", "文档过长，切块失败");
            }
            throw new KnowledgeExtractException("KB_FILE_INVALID", "PDF损坏或格式错误");
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().toLowerCase().contains("password")) {
                throw new KnowledgeExtractException("KB_FILE_ENCRYPTED", "PDF已加密，无法解析");
            }
            throw new KnowledgeExtractException("KB_FILE_INVALID", "PDF损坏或格式错误");
        }
    }
}
