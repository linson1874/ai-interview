package com.itlzy.aiinterview.modules.resume.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("t_resume_analysis")
public class ResumeAnalysis {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private Long resumeId;
    private String inputHash;
    private String documentFormat;
    private String fileSha256;
    private String extractedTextSnapshot;

    private String status;  // QUEUED/ANALYZING/SUCCEEDED/FAILED
    private String stage;   // QUEUED/SCORING/ASSEMBLING/COMPLETED/FAILED
    private Integer progress;

    private String reportJson;
    private String failureCode;
    private String failureMessage;

    private Integer deliveryCount;
    private java.time.LocalDateTime leaseUntil;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
