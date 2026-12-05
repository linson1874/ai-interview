package com.itlzy.aiinterview.modules.ai.vo;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

@Data
public class QuestionItemVO {

    private Long id; // 题目身份证——07 作答端点 /answer/{qid} 的引用键（06§2 形状漏项，工单③验收前补上）
    private String category; // 八股|项目|场景|HR
    private Integer difficulty;
    private String question;

    /** 合同15：生成时用于校验顺序，不落库 */
    @JsonIgnore
    private Integer roundNo;
}
