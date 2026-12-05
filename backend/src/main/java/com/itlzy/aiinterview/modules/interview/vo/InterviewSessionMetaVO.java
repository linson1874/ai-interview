package com.itlzy.aiinterview.modules.interview.vo;

import lombok.Data;
import java.util.List;

@Data
public class InterviewSessionMetaVO {
    private Long resumeId;
    private String targetRole;
    private List<RoundPlanItemVO> roundPlan;

    @Data
    public static class RoundPlanItemVO {
        private String focus;
        private String difficulty;
    }
}
