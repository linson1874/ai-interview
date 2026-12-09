package com.itlzy.aiinterview.infrastructure.file;

/**
 * 简历文档处理异常
 * 错误码：PDF_INVALID / PDF_ENCRYPTED / PDF_TOO_LARGE / PDF_PAGE_LIMIT / PDF_TEXT_UNREADABLE / STORAGE_UNAVAILABLE
 */
public class ResumeDocumentException extends Exception {
    private final String errorCode;

    public ResumeDocumentException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
