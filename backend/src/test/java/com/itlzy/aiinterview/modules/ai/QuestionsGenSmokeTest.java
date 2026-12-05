package com.itlzy.aiinterview.modules.ai;

import com.itlzy.aiinterview.modules.ai.dto.GenerateDTO;
import com.itlzy.aiinterview.modules.user.dto.LoginDTO;
import com.itlzy.aiinterview.modules.user.dto.RegisterDTO;
import com.itlzy.aiinterview.modules.resume.dto.ResumeSaveDTO;
import com.itlzy.aiinterview.modules.ai.service.AiService;
import com.itlzy.aiinterview.modules.user.service.AuthService;
import com.itlzy.aiinterview.modules.resume.service.ResumeService;
import com.itlzy.aiinterview.modules.user.service.UserService;
import com.itlzy.aiinterview.modules.user.JwtUtil;
import com.itlzy.aiinterview.modules.user.vo.LoginVO;
import com.itlzy.aiinterview.modules.ai.vo.QuestionsVO;
import com.itlzy.aiinterview.modules.resume.vo.ResumeListItemVO;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class QuestionsGenSmokeTest {

    @Autowired private UserService userService;
    @Autowired private AuthService authService;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ResumeService resumeService;
    @Autowired private AiService aiService;

    @Test
    @Disabled("G1付费冒烟：真打 DeepSeek 烧余额，充值后摘帽运行；跑完把打印的 usage 回填合同05 §2（承诺项）")
    void g1GenerateQuestionsSmoke() {
        // 数据准备（直调 Service 绕过参数校验，字段值须手动符合规则）
        String username = "day8g1_" + System.currentTimeMillis();
        RegisterDTO reg = new RegisterDTO();
        reg.setUsername(username);
        reg.setPassword("day8test123");           // ≥6位，符合注册规则
        reg.setNickname("出题冒烟");
        userService.register(reg);

        LoginDTO loginDto = new LoginDTO();
        loginDto.setUsername(username);
        loginDto.setPassword("day8test123");
        LoginVO login = authService.login(loginDto);   // 真实管道：BCrypt比对+Redis写存根
        Long userId = jwtUtil.parseUserId(login.getToken());  // 拦截器第一关同款工具复用

        ResumeSaveDTO resume = new ResumeSaveDTO();
        resume.setRealName("测试考生");
        resume.setTargetJob("Java后端开发");
        resume.setEducation("XX大学计算机科学与技术专业");
        resume.setSkills(List.of("Java", "Spring Boot", "MySQL", "Redis"));
        resume.setSelfIntro("一名有两段实习经历、熟悉Spring Boot和MySQL的应届生候选人。");
        resumeService.create(userId, resume);

        Long resumeId = resumeService.page(userId, 1, 10).getList().get(0).getId();

        // count 不填，走缺省 5 题
        GenerateDTO dto = new GenerateDTO();
        dto.setResumeId(resumeId);
        QuestionsVO result = aiService.generateQuestions(userId, dto);

        // 断言
        assertNotNull(result.getQuestions());
        assertEquals(5, result.getQuestions().size(), "count缺省应出5题(R4)");
        for (var q : result.getQuestions()) {
            assertTrue(List.of("八股", "项目", "场景", "HR").contains(q.getCategory()),
                    "category 必须为合法枚举值，实际=" + q.getCategory());
            assertTrue(List.of(1, 2, 3).contains(q.getDifficulty()), "difficulty必须1-3");
            assertFalse(q.getQuestion() == null || q.getQuestion().isBlank(), "题干非空");
        }
        assertNotNull(result.getModel(), "model来自响应元数据回显");
        assertTrue(result.getUsage().getPromptTokens() > 0, "usage非零(G1期望)");

        System.out.printf("prompt=%d completion=%d model=%s%n",
                result.getUsage().getPromptTokens(),
                result.getUsage().getCompletionTokens(),
                result.getModel());
    }
}