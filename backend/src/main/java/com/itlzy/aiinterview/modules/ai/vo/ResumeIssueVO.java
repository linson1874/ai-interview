package com.itlzy.aiinterview.modules.ai.vo;

import lombok.Data;

@Data
public class ResumeIssueVO {
    private String id;           // [a-z0-9-]{1,40}
    private String priority;     // high/medium/low
    private String dimensionId;
    private String title;        // 2-32字
    private SourceLocation sourceLocation;
    private String sourceText;   // 1-160字原文
    private String reason;       // 2-160字
    private String suggestion;   // 2-200字
}
