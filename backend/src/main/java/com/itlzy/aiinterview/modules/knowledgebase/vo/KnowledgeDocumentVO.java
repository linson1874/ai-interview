package com.itlzy.aiinterview.modules.knowledgebase.vo;

import lombok.Data;

@Data
public class KnowledgeDocumentVO {
    private Long id;
    private String name;
    private String fileName;
    private String format;
    private String category;
    private Long fileSize;
    private String status;
    private Integer chunkCount;
    private String createTime;
    private String failureCode;
    private String failureMessage;
}
