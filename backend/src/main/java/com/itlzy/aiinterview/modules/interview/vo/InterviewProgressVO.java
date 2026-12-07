package com.itlzy.aiinterview.modules.interview.vo;

/**
 * 合同15：进行中场次进度（仅 answer_flow_version=1 且 status=1 时返回）
 */
public class InterviewProgressVO {

    /**
     * 当前唯一可作答/决策的题目ID；COMPLETE 时为 null
     */
    private Long activeQuestionId;

    /**
     * ANSWER=等待作答；FOLLOWUP_DECISION=等待自动追问决策；COMPLETE=无待作答题
     */
    private String phase;   // ANSWER | FOLLOWUP_DECISION | COMPLETE

    public Long getActiveQuestionId() {
        return activeQuestionId;
    }

    public void setActiveQuestionId(Long activeQuestionId) {
        this.activeQuestionId = activeQuestionId;
    }

    public String getPhase() {
        return phase;
    }

    public void setPhase(String phase) {
        this.phase = phase;
    }
}
