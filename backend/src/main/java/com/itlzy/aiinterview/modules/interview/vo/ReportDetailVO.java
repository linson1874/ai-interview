package com.itlzy.aiinterview.modules.interview.vo;

import lombok.Data;

import java.util.List;

@Data
public class ReportDetailVO {

    private Long id;
    private String category;
    private Integer difficulty;
    private String question;
    private String userAnswer;
    private Integer score;
    private String scoreComment;

    private List<ReportFollowupVO> followups;

    private List<String> tags;
}
