package com.itlzy.aiinterview.modules.ai.vo;

import lombok.Data;

@Data
public class ReportImprovementVO {
    private String id;
    private String priority;
    private String title;
    private String evidenceSummary;
    private String missing;
    private String exampleHeading;
    private String exampleAnswer;
}
