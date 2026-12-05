package com.itlzy.aiinterview.modules.interview.vo;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/** 场次轮询面（合同06 §2 GET /interview/{id}）：questions 仅 status=1 时非空（R1 题目窗口条款） */
@Data
public class InterviewDetailVO {

    private Long id;
    private Integer status;
    private Integer questionCount;
    private LocalDateTime createTime;

    /** 生成中（0/4）与失败（3）时为 null——前端看 status 决定画进度还是画题 */
    private List<InterviewQuestionStateVO> questions;

    /** 合同15：仅新流程且进行中返回；旧场次与非进行中状态为 null。 */
    private InterviewProgressVO progress;

    /** 场次元数据（合同14）：targetRole/roundPlan，任意状态都回传 */
    private InterviewSessionMetaVO sessionMeta;
}
