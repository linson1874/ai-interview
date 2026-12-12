package com.itlzy.aiinterview.modules.knowledgebase.extract;

import java.util.ArrayList;
import java.util.List;

/** 按段落边界切块；保留 page/section 元数据。 */
public final class TextChunker {

    private TextChunker() {
    }

    public static List<KnowledgeTextChunk> chunkPlain(String text, Integer pageNo, String sectionTitle,
                                                     int chunkSize, int overlap, int startIndex) {
        List<KnowledgeTextChunk> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        int size = Math.max(100, chunkSize);
        // overlap 必须严格小于 chunkSize，且最多占一半，避免每轮只前进 1 字符
        int ov = Math.max(0, Math.min(overlap, size / 2));
        if (ov >= size) {
            ov = Math.max(0, size / 4);
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (normalized.isEmpty()) {
            return out;
        }
        if (normalized.length() <= size) {
            out.add(new KnowledgeTextChunk(startIndex, normalized, pageNo, sectionTitle));
            return out;
        }
        int index = startIndex;
        int pos = 0;
        int guard = 0;
        // 与下方最小步进 size/4 对齐，避免误触上限；触顶则失败，禁止静默丢尾
        int minStep = Math.max(1, size / 4);
        int maxChunks = Math.max(1, (normalized.length() / minStep) + 16);
        while (pos < normalized.length()) {
            if (++guard > maxChunks) {
                throw new IllegalStateException("CHUNK_OVERFLOW");
            }
            int end = Math.min(normalized.length(), pos + size);
            if (end < normalized.length()) {
                int breakAt = findBreak(normalized, pos, end);
                if (breakAt > pos + size / 3) {
                    end = breakAt;
                }
            }
            String piece = normalized.substring(pos, end).trim();
            if (!piece.isEmpty()) {
                out.add(new KnowledgeTextChunk(index++, piece, pageNo, sectionTitle));
            }
            if (end >= normalized.length()) {
                break;
            }
            int next = end - ov;
            pos = Math.max(pos + minStep, next);
        }
        return out;
    }

    private static int findBreak(String text, int from, int to) {
        for (int i = to; i > from; i--) {
            char c = text.charAt(i - 1);
            if (c == '\n' || c == '。' || c == '！' || c == '？' || c == '.' || c == '!' || c == '?') {
                return i;
            }
        }
        for (int i = to; i > from; i--) {
            if (Character.isWhitespace(text.charAt(i - 1))) {
                return i;
            }
        }
        return to;
    }
}
