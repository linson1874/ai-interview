package com.itlzy.aiinterview.modules.knowledgebase.extract;

public class KnowledgeExtractException extends Exception {
    private final String errorCode;

    public KnowledgeExtractException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
