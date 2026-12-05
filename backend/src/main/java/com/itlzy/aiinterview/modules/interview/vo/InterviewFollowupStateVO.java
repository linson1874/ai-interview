package com.itlzy.aiinterview.modules.interview.vo;

import lombok.Data;
import java.util.List;

@Data
public class InterviewFollowupStateVO {
    private Long id;
    private String question;
    private String strategy;
    private Integer depth;
    private String userAnswer;
    private Integer score;
    private List<InterviewFollowupStateVO> followups;
}
