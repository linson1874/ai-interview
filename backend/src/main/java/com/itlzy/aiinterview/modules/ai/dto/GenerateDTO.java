package com.itlzy.aiinterview.modules.ai.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class GenerateDTO {

    private Long resumeId;

    @Min(value = 1,message = "题目数量需在1-5之间")
    @Max(value = 5,message = "题目数量需在1-5之间")
    private Integer count;

    private String targetRole;

    private java.util.List<RoundPlanItem> roundPlan;

    @Data
    public static class RoundPlanItem {
        private String focus;
        private String difficulty;
    }
}
