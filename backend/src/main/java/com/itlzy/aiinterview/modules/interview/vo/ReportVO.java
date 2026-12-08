package com.itlzy.aiinterview.modules.interview.vo;

import com.itlzy.aiinterview.modules.ai.vo.ReportDimensionVO;
import com.itlzy.aiinterview.modules.ai.vo.ReportImprovementVO;
import com.itlzy.aiinterview.modules.ai.vo.ReportStrengthVO;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

@Data
public class ReportVO {

    private Integer reportStatus;

    private BigDecimal overallScore;  // J4: 总分 = 5分制加权；P10: <3题样本门

    private Integer scoredCount;  // J4: 已评题数
    private Integer totalCount;   // P10: 总题数

    private String summary;

    private List<WeakPointVO> weakPoints;

    private List<ReportDetailVO> details;

    /** 合同13：从 t_interview 读取的场次快照，修改关联简历不影响历史报告 */
    private String headline;

    private ReportSessionMetaVO sessionMeta;

    private List<ReportDimensionVO> dimensions;

    private List<ReportStrengthVO> strengths;

    private List<ReportImprovementVO> improvements;
}
