package com.itlzy.aiinterview.modules.interview.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

@Data
public class CreateInterviewDTO {

    private Long resumeId;

    @Min(value = 1, message = "题目数量需在1-10之间")
    @Max(value = 10, message = "题目数量需在1-10之间")
    private Integer count;
 
    private String targetRole;

    private java.util.List<RoundPlanItem> roundPlan;

    @Data
    public static class RoundPlanItem {
        private String focus;
        private String difficulty;
    }

}
