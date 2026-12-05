package com.itlzy.aiinterview.modules.interview.vo;

import lombok.Data;

import java.util.List;

/** 进行中场次详情的主问题状态（合同14 §3.1），与模型出题 Schema 分离。 */
@Data
public class InterviewQuestionStateVO {
    private Long id;
    private String category;
    private Integer difficulty;

    private String question;
    private String userAnswer;
    private Integer score;
    private List<InterviewFollowupStateVO> followups; // 追问树使用独立字段集（合同14 §3.1）
}
