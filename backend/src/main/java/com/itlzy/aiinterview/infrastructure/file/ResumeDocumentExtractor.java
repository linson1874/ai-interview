package com.itlzy.aiinterview.infrastructure.file;

import java.io.InputStream;

/**
 * 简历文档提取器接口
 * 支持多种格式（PDF/DOCX），每种格式对应一个实现
 */
public interface ResumeDocumentExtractor {

    /**
     * 支持的文档格式
     */
    String getSupportedFormat();

    /**
     * 校验并提取文档文本
     * @param input 文档输入流
     * @param originalFilename 原始文件名（用于错误提示）
     * @return 提取结果，包含页数、文本、来源标记
     * @throws ResumeDocumentException 格式错误、加密、超限、无文本等
     */
    ExtractResult extract(InputStream input, String originalFilename) throws ResumeDocumentException;

    class ExtractResult {
        public final int pageCount;
        public final String extractedText; // 带页码标记的清洗文本
        public final long charCount;

        public ExtractResult(int pageCount, String extractedText, long charCount) {
            this.pageCount = pageCount;
            this.extractedText = extractedText;
            this.charCount = charCount;
        }
    }
}
