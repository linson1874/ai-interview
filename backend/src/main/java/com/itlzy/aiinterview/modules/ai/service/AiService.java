package com.itlzy.aiinterview.modules.ai.service;

import com.itlzy.aiinterview.modules.ai.dto.GenerateDTO;
import com.itlzy.aiinterview.modules.interview.entity.InterviewQuestion;
import com.itlzy.aiinterview.modules.ai.vo.ChatVO;
import com.itlzy.aiinterview.modules.ai.vo.QuestionsVO;
import com.itlzy.aiinterview.modules.ai.vo.ReportSchema;
import com.itlzy.aiinterview.modules.ai.vo.ScoringSchema;

import java.util.List;

/** AI 能力接口：对话/出题/评分/报告定性段。
 *  @author 林子阳 */
public interface AiService {

    ChatVO chat(String question);

    /** 文本向量化（合同13报告检索/相似度用） */
    String embed(String text);

    QuestionsVO generateQuestions(Long userId, GenerateDTO dto);

    /** 合同15：为新场次生成主问题；无简历时保留 roundNo=1 给服务端固定开场题。 */
    QuestionsVO generateSequentialQuestions(Long userId, GenerateDTO dto);

    ScoringSchema scoreQuestion(String questionContent,Integer difficulty,String userAnswer);

    /** 合同13 J3：生成完整报告（headline/dimensions/strengths/improvements）；总分由 ScoreCalculator 负责 */
    ReportSchema generateReport(List<InterviewQuestion> questions);

    /** 合同12: 生成简历分析报告（4维度） */
    com.itlzy.aiinterview.modules.ai.vo.ResumeAnalysisReportSchema generateResumeAnalysis(String extractedText);
}
