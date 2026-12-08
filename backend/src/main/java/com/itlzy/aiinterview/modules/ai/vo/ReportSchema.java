package com.itlzy.aiinterview.modules.ai.vo;

import com.itlzy.aiinterview.modules.interview.vo.WeakPointVO;

import lombok.Data;

import java.util.List;

@Data
public class ReportSchema {
    private String summary;
    private List<WeakPointVO> weakPoints;
    private String headline;
    private List<ReportDimensionVO> dimensions;
    private List<ReportStrengthVO> strengths;
    private List<ReportImprovementVO> improvements;
}
