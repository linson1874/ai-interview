package com.itlzy.aiinterview.modules.knowledgebase.extract;

import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public class DocxKnowledgeExtractor implements KnowledgeDocumentExtractor {

    private final int minChars;

    public DocxKnowledgeExtractor(int minChars) {
        this.minChars = minChars;
    }

    @Override
    public String format() {
        return "DOCX";
    }

    @Override
    public List<KnowledgeTextChunk> extract(InputStream input, int chunkSize, int overlap) throws KnowledgeExtractException {
        try (XWPFDocument doc = new XWPFDocument(input)) {
            List<KnowledgeTextChunk> chunks = new ArrayList<>();
            String currentSection = null;
            StringBuilder buf = new StringBuilder();
            int nextIndex = 0;
            long totalChars = 0;

            for (IBodyElement element : doc.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    String text = paragraph.getText();
                    if (text == null || text.isBlank()) {
                        continue;
                    }
                    text = text.trim();
                    String style = paragraph.getStyle();
                    boolean heading = style != null && style.toLowerCase().startsWith("heading");
                    if (heading) {
                        FlushResult flushed = flushBuffer(buf, currentSection, chunkSize, overlap, nextIndex);
                        chunks.addAll(flushed.chunks());
                        nextIndex = flushed.nextIndex();
                        currentSection = text.length() > 255 ? text.substring(0, 255) : text;
                        continue;
                    }
                    if (!buf.isEmpty()) {
                        buf.append('\n');
                    }
                    buf.append(text);
                    totalChars += text.length();
                } else if (element instanceof XWPFTable table) {
                    FlushResult flushed = flushBuffer(buf, currentSection, chunkSize, overlap, nextIndex);
                    chunks.addAll(flushed.chunks());
                    nextIndex = flushed.nextIndex();

                    String tableText = flattenTable(table);
                    if (!tableText.isBlank()) {
                        totalChars += tableText.length();
                        List<KnowledgeTextChunk> part = TextChunker.chunkPlain(
                                tableText, null,
                                currentSection == null ? "表格" : currentSection,
                                chunkSize, overlap, nextIndex);
                        chunks.addAll(part);
                        nextIndex += part.size();
                    }
                }
            }
            FlushResult flushed = flushBuffer(buf, currentSection, chunkSize, overlap, nextIndex);
            chunks.addAll(flushed.chunks());

            if (totalChars < minChars || chunks.isEmpty()) {
                throw new KnowledgeExtractException("KB_EMPTY_TEXT", "未能提取到足够文本");
            }
            return chunks;
        } catch (KnowledgeExtractException e) {
            throw e;
        } catch (IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().contains("CHUNK_OVERFLOW")) {
                throw new KnowledgeExtractException("KB_PARSE_FAILED", "文档过长，切块失败");
            }
            throw new KnowledgeExtractException("KB_FILE_INVALID", "DOCX损坏或格式错误");
        } catch (IOException e) {
            throw new KnowledgeExtractException("KB_FILE_INVALID", "DOCX损坏或格式错误");
        }
    }

    private FlushResult flushBuffer(StringBuilder buf, String section, int chunkSize, int overlap, int nextIndex) {
        if (buf.isEmpty()) {
            return new FlushResult(List.of(), nextIndex);
        }
        List<KnowledgeTextChunk> part = TextChunker.chunkPlain(buf.toString(), null, section, chunkSize, overlap, nextIndex);
        buf.setLength(0);
        return new FlushResult(part, nextIndex + part.size());
    }

    private String flattenTable(XWPFTable table) {
        StringBuilder tableBuf = new StringBuilder();
        appendTable(table, tableBuf);
        return tableBuf.toString().trim();
    }

    private void appendTable(XWPFTable table, StringBuilder out) {
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            for (XWPFTableCell cell : row.getTableCells()) {
                String cellText = cell.getText();
                if (cellText != null && !cellText.isBlank()) {
                    cells.add(cellText.trim());
                }
                for (XWPFTable nested : cell.getTables()) {
                    String nestedText = flattenTable(nested);
                    if (!nestedText.isBlank()) {
                        cells.add(nestedText);
                    }
                }
            }
            if (!cells.isEmpty()) {
                if (!out.isEmpty()) {
                    out.append('\n');
                }
                out.append(String.join(" | ", cells));
            }
        }
    }

    private record FlushResult(List<KnowledgeTextChunk> chunks, int nextIndex) {}
}
