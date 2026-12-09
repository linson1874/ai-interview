package com.itlzy.aiinterview.infrastructure.file;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * PDFBox PDF文本提取器
 * 按页提取，保留页码标记 [PAGE n]
 */
public class PdfBoxExtractor implements ResumeDocumentExtractor {

    private final int maxPages;
    private final int minChars;

    public PdfBoxExtractor(int maxPages, int minChars) {
        this.maxPages = maxPages;
        this.minChars = minChars;
    }

    @Override
    public String getSupportedFormat() {
        return "PDF";
    }

    @Override
    public ExtractResult extract(InputStream input, String originalFilename) throws ResumeDocumentException {
        byte[] bytes;
        try {
            bytes = input.readAllBytes();
        } catch (IOException e) {
            throw new ResumeDocumentException("PDF_INVALID", "读取文件失败");
        }

        // 检测文件签名（PDF魔数 %PDF）
        if (bytes.length < 4 || bytes[0] != '%' || bytes[1] != 'P' || bytes[2] != 'D' || bytes[3] != 'F') {
            throw new ResumeDocumentException("PDF_INVALID", "不是有效的PDF文件");
        }

        PDDocument doc;
        try {
            doc = Loader.loadPDF(bytes);
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().contains("password")) {
                throw new ResumeDocumentException("PDF_ENCRYPTED", "PDF已加密，无法解析");
            }
            throw new ResumeDocumentException("PDF_INVALID", "PDF损坏或格式错误");
        }

        try {
            if (doc.isEncrypted()) {
                throw new ResumeDocumentException("PDF_ENCRYPTED", "PDF已加密，无法解析");
            }
            int pageCount = doc.getNumberOfPages();
            if (pageCount > maxPages) {
                throw new ResumeDocumentException("PDF_PAGE_LIMIT", "PDF页数超过限制（最多" + maxPages + "页）");
            }

            PDFTextStripper stripper = new PDFTextStripper();
            List<String> pages = new ArrayList<>();
            long totalChars = 0;

            for (int i = 1; i <= pageCount; i++) {
                stripper.setStartPage(i);
                stripper.setEndPage(i);
                String text = stripper.getText(doc);
                if (text != null) {
                    // 清洗：Unicode NFC + 连续空白归一
                    text = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC)
                            .replaceAll("[\\s\\u00A0]+", " ")
                            .trim();
                    pages.add("[PAGE " + i + "]\n" + text);
                    totalChars += text.length();
                }
            }

            if (totalChars < minChars) {
                throw new ResumeDocumentException("PDF_TEXT_UNREADABLE", "提取文本过少（至少" + minChars + "字符）");
            }

            String extractedText = String.join("\n\n", pages);
            return new ExtractResult(pageCount, extractedText, totalChars);

        } catch (IOException e) {
            throw new ResumeDocumentException("PDF_INVALID", "PDF文本提取失败");
        } finally {
            try {
                doc.close();
            } catch (IOException ignored) {}
        }
    }
}
