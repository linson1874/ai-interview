package com.itlzy.aiinterview.modules.ai.service.impl;

import com.itlzy.aiinterview.modules.interview.entity.InterviewQuestion;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 合同13维度材料边界：未评分主问题与追问不得进入维度样本。 */
class ReportDimensionMaterialTest {

    @Test
    void 维度材料只包含已评分主问题的答案和评分意见() {
        InterviewQuestion scoredMain = question(
                11L, null, 4, "主问题一", "主问题答案", "主问题评分意见");
        InterviewQuestion unscoredMain = question(
                12L, null, null, "未评分主问题", "不应进入的答案", "不应进入的意见");
        InterviewQuestion scoredFollowup = question(
                13L, 11L, 5, "追问题", "不应进入的追问答案", "不应进入的追问意见");

        String material = AiServiceImpl.buildDimensionMaterial(
                List.of(scoredMain, unscoredMain, scoredFollowup));

        assertTrue(material.contains("主问题一"));
        assertTrue(material.contains("主问题答案"));
        assertTrue(material.contains("主问题评分意见"));
        assertTrue(material.contains("|4|"));
        assertFalse(material.contains("未评分主问题"));
        assertFalse(material.contains("不应进入的答案"));
        assertFalse(material.contains("追问题"));
        assertFalse(material.contains("追问答案"));
    }

    private InterviewQuestion question(
            Long id, Long parentId, Integer score, String content, String answer, String comment) {
        InterviewQuestion question = new InterviewQuestion();
        question.setId(id);
        question.setParentQuestionId(parentId);
        question.setScore(score);
        question.setCategory("八股");
        question.setDifficulty(2);
        question.setQuestionContent(content);
        question.setUserAnswer(answer);
        question.setScoreComment(comment);
        return question;
    }
}
