package com.itlzy.aiinterview.modules.knowledgebase.vo;

import lombok.Data;

@Data
public class AskSourceVO {
    private Long documentId;
    private String fileName;
    private Long chunkId;
    private Integer pageNo;
    private String sectionTitle;
    private String excerpt;
}
