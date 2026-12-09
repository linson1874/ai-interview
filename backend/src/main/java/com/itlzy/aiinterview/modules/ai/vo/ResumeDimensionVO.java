package com.itlzy.aiinterview.modules.ai.vo;

import lombok.Data;

@Data
public class ResumeDimensionVO {
    private String id;      // roleFit/experienceEvidence/skillEvidence/structureClarity
    private String name;
    private Integer score;  // 可空（未明确目标时roleFit为null）
    private Integer maxScore;
    private String note;    // 10-100字
}
