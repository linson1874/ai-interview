package com.itlzy.aiinterview.modules.knowledgebase.extract;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PlainTextKnowledgeExtractor implements KnowledgeDocumentExtractor {

    private static final Pattern MD_HEADING = Pattern.compile("^(#{1,6})\\s+(.+)$", Pattern.MULTILINE);

    private final String format;
    private final int minChars;

    public PlainTextKnowledgeExtractor(String format, int minChars) {
        this.format = format;
        this.minChars = minChars;
    }

    @Override
    public String format() {
        return format;
    }

    @Override
    public List<KnowledgeTextChunk> extract(InputStream input, int chunkSize, int overlap) throws KnowledgeExtractException {
        String text;
        try {
            byte[] bytes = input.readAllBytes();
            text = new String(bytes, StandardCharsets.UTF_8).replace("﻿", "").trim();
            // UTF-8 解码后替换符过多，视为非 UTF-8 文本
            if (!text.isEmpty()) {
                int replacement = 0;
                for (int i = 0; i < text.length(); i++) {
                    if (text.charAt(i) == '\uFFFD') {
                        replacement++;
                    }
                }
                if (replacement * 20 > text.length()) {
                    throw new KnowledgeExtractException("KB_FILE_INVALID", "文本编码无效，请使用 UTF-8");
                }
            }
        } catch (KnowledgeExtractException e) {
            throw e;
        } catch (IOException e) {
            throw new KnowledgeExtractException("KB_FILE_INVALID", "读取文件失败");
        }
        if (text.length() < minChars) {
            throw new KnowledgeExtractException("KB_EMPTY_TEXT", "未能提取到足够文本");
        }
        try {
            if ("MD".equals(format)) {
                return chunkMarkdown(text, chunkSize, overlap);
            }
            return TextChunker.chunkPlain(text, null, null, chunkSize, overlap, 0);
        } catch (IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().contains("CHUNK_OVERFLOW")) {
                throw new KnowledgeExtractException("KB_PARSE_FAILED", "文档过长，切块失败");
            }
            throw e;
        }
    }

    private List<KnowledgeTextChunk> chunkMarkdown(String text, int chunkSize, int overlap) {
        List<KnowledgeTextChunk> chunks = new ArrayList<>();
        Matcher m = MD_HEADING.matcher(text);
        List<int[]> headings = new ArrayList<>();
        while (m.find()) {
            headings.add(new int[]{m.start(), m.end()});
        }
        if (headings.isEmpty()) {
            return TextChunker.chunkPlain(text, null, null, chunkSize, overlap, 0);
        }
        int nextIndex = 0;
        for (int i = 0; i < headings.size(); i++) {
            int titleStart = headings.get(i)[0];
            int titleEnd = headings.get(i)[1];
            int bodyEnd = (i + 1 < headings.size()) ? headings.get(i + 1)[0] : text.length();
            String titleLine = text.substring(titleStart, titleEnd).trim();
            String section = titleLine.replaceFirst("^#+\\s*", "");
            if (section.length() > 255) {
                section = section.substring(0, 255);
            }
            String body = text.substring(titleEnd, bodyEnd).trim();
            String combined = section + "\n" + body;
            List<KnowledgeTextChunk> part = TextChunker.chunkPlain(combined, null, section, chunkSize, overlap, nextIndex);
            chunks.addAll(part);
            nextIndex += part.size();
        }
        // 标题前的前言
        if (headings.get(0)[0] > 0) {
            String preface = text.substring(0, headings.get(0)[0]).trim();
            if (!preface.isEmpty()) {
                List<KnowledgeTextChunk> pref = TextChunker.chunkPlain(preface, null, null, chunkSize, overlap, nextIndex);
                chunks.addAll(0, pref);
                // 重新编号
                List<KnowledgeTextChunk> renumbered = new ArrayList<>();
                for (int i = 0; i < chunks.size(); i++) {
                    KnowledgeTextChunk c = chunks.get(i);
                    renumbered.add(new KnowledgeTextChunk(i, c.content(), c.pageNo(), c.sectionTitle()));
                }
                return renumbered;
            }
        }
        return chunks;
    }
}
