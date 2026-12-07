package com.itlzy.aiinterview.modules.interview.vo;

/**
 * 合同15：advance 端点响应
 */
public class InterviewAdvanceVO {

    /**
     * ASK_FOLLOWUP | ADVANCE_MAIN | COMPLETE
     */
    private String action;

    /**
     * 仅 action=ASK_FOLLOWUP 时非 null
     */
    private FollowupVO followup;

    /**
     * 当前进度
     */
    private InterviewProgressVO progress;

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public FollowupVO getFollowup() {
        return followup;
    }

    public void setFollowup(FollowupVO followup) {
        this.followup = followup;
    }

    public InterviewProgressVO getProgress() {
        return progress;
    }

    public void setProgress(InterviewProgressVO progress) {
        this.progress = progress;
    }
}