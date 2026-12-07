package com.itlzy.aiinterview.modules.interview.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.itlzy.aiinterview.common.BusinessException;
import com.itlzy.aiinterview.common.ResultCode;
import com.itlzy.aiinterview.modules.interview.entity.Interview;
import com.itlzy.aiinterview.modules.interview.entity.InterviewQuestion;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewMapper;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewQuestionMapper;
import com.itlzy.aiinterview.modules.interview.vo.InterviewProgressVO;
import com.itlzy.aiinterview.modules.interview.config.FollowupProperties;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** 合同15：短事务内锁住场次行，仲裁版本1场次的作答、评分、追问写入和交卷。 */
@Service
public class InterviewWriteService {

    private final InterviewMapper interviewMapper;
    private final InterviewQuestionMapper questionMapper;
    private final FollowupProperties followupProperties;

    public InterviewWriteService(InterviewMapper interviewMapper,
                                 InterviewQuestionMapper questionMapper,
                                 FollowupProperties followupProperties) {
        this.interviewMapper = interviewMapper;
        this.questionMapper = questionMapper;
        this.followupProperties = followupProperties;
    }

    @Transactional
    public InterviewQuestion saveAnswer(Long userId, Long interviewId, Long questionId, String answer) {
        Interview interview = lockOwnedInterview(userId, interviewId);
        requireInProgress(interview);
        if (!Integer.valueOf(1).equals(interview.getAnswerFlowVersion())) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "当前场次状态已变化，请刷新后重试");
        }

        List<InterviewQuestion> questions = loadQuestions(interviewId);
        InterviewProgressVO progress = InterviewProgressResolver.resolve(
                questions, followupProperties.getMaxPerInterview());
        if (!"ANSWER".equals(progress.getPhase()) || !questionId.equals(progress.getActiveQuestionId())) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "请先完成当前问题");
        }

        InterviewQuestion question = questions.stream()
                .filter(item -> questionId.equals(item.getId()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除"));
        if (questionMapper.update(null, new LambdaUpdateWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getId, questionId)
                .eq(InterviewQuestion::getInterviewId, interviewId)
                .isNull(InterviewQuestion::getScore)
                .set(InterviewQuestion::getUserAnswer, answer)
                .set(InterviewQuestion::getScore, null)
                .set(InterviewQuestion::getScoreComment, null)
                .set(InterviewQuestion::getRefAnswer, null)) != 1) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "请先完成当前问题");
        }
        question.setUserAnswer(answer);
        question.setScore(null);
        question.setScoreComment(null);
        question.setRefAnswer(null);
        return question;
    }

    @Transactional
    public boolean saveScore(Long userId, Long interviewId, Long questionId, String answer,
                             Integer score, String comment, String refAnswer) {
        Interview interview = lockOwnedInterview(userId, interviewId);
        if (interview.getStatus() != 1
                || !Integer.valueOf(1).equals(interview.getAnswerFlowVersion())) {
            return false;
        }
        return questionMapper.update(null, new LambdaUpdateWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getId, questionId)
                .eq(InterviewQuestion::getInterviewId, interviewId)
                .eq(InterviewQuestion::getUserAnswer, answer)
                .isNull(InterviewQuestion::getScore)
                .set(InterviewQuestion::getScore, score)
                .set(InterviewQuestion::getScoreComment, comment)
                .set(InterviewQuestion::getRefAnswer, refAnswer)) == 1;
    }

    @Transactional
    public void finishSequential(Long userId, Long interviewId) {
        Interview interview = lockOwnedInterview(userId, interviewId);
        requireInProgress(interview);
        if (interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                .eq(Interview::getId, interviewId)
                .eq(Interview::getUserId, userId)
                .eq(Interview::getStatus, 1)
                .set(Interview::getStatus, 2)) != 1) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "已交卷或场次未完成，请勿重复提交");
        }
    }

    @Transactional
    public InterviewQuestion saveSequentialFollowup(Long userId, Long interviewId,
                                                    InterviewQuestion parent,
                                                    String strategy, String content,
                                                    String source, Long kbQuestionId) {
        Interview interview = lockOwnedInterview(userId, interviewId);
        requireInProgress(interview);
        if (!Integer.valueOf(1).equals(interview.getAnswerFlowVersion())) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "当前场次不支持自动推进");
        }

        InterviewQuestion ownedParent = questionMapper.selectOne(new LambdaQueryWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getId, parent.getId())
                .eq(InterviewQuestion::getInterviewId, interviewId));
        if (ownedParent == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        if (ownedParent.getScore() == null) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "该题尚未判分，无法追问");
        }
        InterviewQuestion existing = questionMapper.selectOne(new LambdaQueryWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getInterviewId, interviewId)
                .eq(InterviewQuestion::getParentQuestionId, ownedParent.getId()));
        if (existing != null) {
            return existing;
        }

        List<InterviewQuestion> questions = loadQuestions(interviewId);
        InterviewProgressVO progress = InterviewProgressResolver.resolve(
                questions, followupProperties.getMaxPerInterview());
        if (!"FOLLOWUP_DECISION".equals(progress.getPhase())
                || !ownedParent.getId().equals(progress.getActiveQuestionId())) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "请先完成当前问题");
        }

        InterviewQuestion followup = new InterviewQuestion();
        followup.setInterviewId(interviewId);
        followup.setQuestionContent(content);
        followup.setCategory(ownedParent.getCategory());
        followup.setDifficulty(ownedParent.getDifficulty());
        followup.setOrderNo(ownedParent.getOrderNo());
        followup.setParentQuestionId(ownedParent.getId());
        followup.setStrategy(strategy);
        followup.setSource(source);
        followup.setKbQuestionId(kbQuestionId);
        try {
            questionMapper.insert(followup);
        } catch (DuplicateKeyException duplicate) {
            // 正常并发由场次锁串行；保留 uk_parent 作为最后一道约束。
            throw duplicate;
        }
        return followup;
    }

    private Interview lockOwnedInterview(Long userId, Long interviewId) {
        Interview interview = interviewMapper.selectOne(new LambdaQueryWrapper<Interview>()
                .eq(Interview::getId, interviewId)
                .eq(Interview::getUserId, userId)
                .last("FOR UPDATE"));
        if (interview == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        return interview;
    }

    private List<InterviewQuestion> loadQuestions(Long interviewId) {
        return questionMapper.selectList(new LambdaQueryWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getInterviewId, interviewId)
                .orderByAsc(InterviewQuestion::getOrderNo)
                .orderByAsc(InterviewQuestion::getId));
    }

    private void requireInProgress(Interview interview) {
        if (interview.getStatus() != 1) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "当前场次不可作答");
        }
    }
}
