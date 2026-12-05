package com.itlzy.aiinterview.modules.ai;

import com.itlzy.aiinterview.common.BusinessException;
import com.itlzy.aiinterview.modules.interview.dto.AnswerDTO;
import com.itlzy.aiinterview.modules.ai.service.AiService;
import com.itlzy.aiinterview.modules.interview.service.InterviewService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** S13（裁决#30）：评分降级必须明示 code=1，不许静默三 null 欺骗客户端；@MockBean 使评分必炸=可控降级零 AI 费用。
 *  直调 Service 不走 HTTP：①病根在降级分支不在协议层；②走 HTTP 需真 token 会顶掉 Apifox 登录态——测试不该有社交副作用。 */
@SpringBootTest
class ScoringDegradationS13Test {

    @Autowired
    private InterviewService interviewService;

    @MockBean
    private AiService aiService;

    @Test
    void scoringFailure_shouldReturnCode1Explicit() {
        when(aiService.scoreQuestion(any(), any(), any())).thenThrow(new RuntimeException("演练：评分必炸"));
        AnswerDTO dto = new AnswerDTO();
        dto.setAnswer("演练作答文本");
        // 固定场次（属 user 5）：先验归属再验降级文案
        BusinessException e = assertThrows(BusinessException.class,
                () -> interviewService.answer(5L, 20L, 74L, dto));
        assertEquals(1, e.getResultCode().getCode());
        assertEquals("本题评分未成功，可重新提交重评", e.getMessage());
    }
}
