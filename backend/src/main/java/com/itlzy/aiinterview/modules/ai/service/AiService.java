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


    QuestionsVO generateQuestions(Long userId, GenerateDTO dto);

    /** 合同15：为新场次生成主问题；无简历时保留 roundNo=1 给服务端固定开场题。 */
    QuestionsVO generateSequentialQuestions(Long userId, GenerateDTO dto);

    ScoringSchema scoreQuestion(String questionContent,Integer difficulty,String userAnswer);

    /** 生成报告的摘要与薄弱点；总分不在此计算 */
    ReportSchema generateReport(List<InterviewQuestion> questions);
}
