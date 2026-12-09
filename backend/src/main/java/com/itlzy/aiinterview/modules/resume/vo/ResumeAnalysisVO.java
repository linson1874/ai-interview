package com.itlzy.aiinterview.modules.resume.vo;

import com.itlzy.aiinterview.modules.ai.vo.ResumeAnalysisReportSchema;
import lombok.Data;

/** 合同12：分析任务对外 VO（report 仅 SUCCEEDED 非空）。 */
@Data
public class ResumeAnalysisVO {
    private Long analysisId;
    private Long resumeId;
    private String status;
    private String stage;
    private Integer progress;
    private String failureCode;
    private String failureMessage;
    private ResumeAnalysisReportSchema report;
}
