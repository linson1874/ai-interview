package com.itlzy.aiinterview.modules.interview.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("t_interview")
public class Interview {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long resumeId;

    /** 状态：0-排队待领取 4-生成中(已认领) 1-进行中 2-已交卷 3-失败 5-已取消（值域与 sql/10 COMMENT 对齐） */
    private Integer status;

    private Integer questionCount;

    /** 合同15：NULL 保持既有场次流程；1 启用顺序作答与自动追问。 */
    private Integer answerFlowVersion;

    private BigDecimal overallScore;

    private String summary;

    private Integer reportStatus;

    private String reportJson;

    private String targetRole;

    private String roundPlan;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}
