package com.itlzy.aiinterview.modules.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.itlzy.aiinterview.modules.interview.entity.InterviewQuestion;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewQuestionMapper;
import com.itlzy.aiinterview.modules.ai.service.AiService;
import com.itlzy.aiinterview.modules.ai.vo.ReportSchema;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

/** 报告链付费冒烟测试：真实数据 → 真实大模型 → 打印报告。 */
@SpringBootTest
class ReportGenSmokeTest {

    @Autowired AiService aiService;
    @Autowired InterviewQuestionMapper questionMapper;

    @Test
    void 真实材料出真实报告() {
        List<InterviewQuestion> qs = questionMapper.selectList(
                new LambdaQueryWrapper<InterviewQuestion>().eq(InterviewQuestion::getInterviewId, 18L));
        ReportSchema r = aiService.generateReport(qs);
        System.out.println("summary=" + r.getSummary());
        r.getWeakPoints().forEach(w ->
                System.out.println(w.getCategory() + " | " + w.getReason() + " | " + w.getEvidence()));
    }
}