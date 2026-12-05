package com.itlzy.aiinterview.modules.interview.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.itlzy.aiinterview.common.BusinessException;
import com.itlzy.aiinterview.modules.interview.async.InterviewStream;
import com.itlzy.aiinterview.common.ResultCode;
import com.itlzy.aiinterview.modules.interview.dto.AnswerDTO;
import com.itlzy.aiinterview.modules.interview.dto.CreateInterviewDTO;
import com.itlzy.aiinterview.modules.interview.entity.Interview;
import com.itlzy.aiinterview.modules.interview.entity.InterviewQuestion;
import com.itlzy.aiinterview.modules.interview.FollowupDecision;
import com.itlzy.aiinterview.modules.interview.FollowupStrategy;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewMapper;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewQuestionMapper;
import com.itlzy.aiinterview.modules.ai.service.AiService;
import com.itlzy.aiinterview.modules.ai.vo.ScoringSchema;
import com.itlzy.aiinterview.common.PageVO;
import com.itlzy.aiinterview.modules.interview.service.InterviewService;
import com.itlzy.aiinterview.modules.interview.service.FollowupService;
import com.itlzy.aiinterview.modules.resume.service.ResumeService;
import com.itlzy.aiinterview.modules.interview.vo.*;
import com.itlzy.aiinterview.modules.review.service.ReviewService;
import com.itlzy.aiinterview.modules.resume.vo.ResumeDetailVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 面试场次业务逻辑：创建/详情/作答/交卷/报告/分页/取消。
 *  @author 林子阳 */
@Service
public class InterviewServiceImpl implements InterviewService {

    private static final Logger log = LoggerFactory.getLogger(InterviewServiceImpl.class);

    private final InterviewMapper interviewMapper;
    private final InterviewQuestionMapper questionMapper;
    private final ResumeService resumeService;
    private final AiService aiService;                 // 同步评分入口
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redisTemplate;   // String 序列化，消息体肉眼可读
    private final ReviewService reviewService;         // 复习入队钩子（内部自吞异常，不影响主链）
    private final InterviewWriteService interviewWriteService;
    private final FollowupService followupService;
    private final com.itlzy.aiinterview.modules.interview.config.FollowupProperties followupProperties;

    public InterviewServiceImpl(InterviewMapper interviewMapper,
                                InterviewQuestionMapper questionMapper,
                                ResumeService resumeService,
                                AiService aiService,
                                StringRedisTemplate redisTemplate,
                                ObjectMapper objectMapper,
                                ReviewService reviewService,
                                InterviewWriteService interviewWriteService,
                                FollowupService followupService,
                                com.itlzy.aiinterview.modules.interview.config.FollowupProperties followupProperties) {
        this.interviewMapper = interviewMapper;
        this.questionMapper = questionMapper;
        this.resumeService = resumeService;
        this.aiService = aiService;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.reviewService = reviewService;
        this.interviewWriteService = interviewWriteService;
        this.followupService = followupService;
        this.followupProperties = followupProperties;
    }

    @Override
    public InterviewCreateVO create(Long userId, CreateInterviewDTO dto) {
        Long resumeId = dto.getResumeId();
        String targetRole = dto.getTargetRole();
        java.util.List<CreateInterviewDTO.RoundPlanItem> roundPlan = dto.getRoundPlan();
        Integer count = dto.getCount() == null ? 5 : dto.getCount();   // R4 兑底：未传时缺省 5 题

        if (resumeId == null) {
            if (targetRole == null || targetRole.trim().isEmpty()) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "请指定简历或填写目标岗位");
            }
            if (targetRole.trim().length() < 2 || targetRole.trim().length() > 50) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "目标岗位名称过短或过长");
            }
        }

        if (resumeId != null) {
            // 校验简历归属，不存在或非本人直接 404（复用 03 detail，05 同款先例）
            try {
                resumeService.detail(userId, resumeId); // 内部会抛 BusinessException 404
            } catch (BusinessException e) {
                if (e.getResultCode().getCode() == ResultCode.NOT_FOUND.getCode()) {
                    throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
                }
                throw e;
            }
        }

        String finalTargetRole = null;
        if (targetRole != null && !targetRole.trim().isEmpty()) {
            if (targetRole.trim().length() < 2 || targetRole.trim().length() > 50) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "目标岗位名称过短或过长");
            }
            finalTargetRole = targetRole.trim();
        } else if (resumeId != null) {
            // 继承简历岗位（创建时读时语义）
            com.itlzy.aiinterview.modules.resume.vo.ResumeDetailVO resume = resumeService.detail(userId, resumeId);
            if (resume != null && resume.getTargetJob() != null) {
                finalTargetRole = resume.getTargetJob();
            }
        }

        if (roundPlan != null) {
            if (roundPlan.size() != count) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "逐题预设数量须与题目数量一致");
            }
            for (CreateInterviewDTO.RoundPlanItem item : roundPlan) {
                if (item == null) {
                    throw new BusinessException(ResultCode.PARAM_INVALID, "考察方向不能为空");
                }
                if (item.getFocus() == null || item.getFocus().trim().isEmpty()) {
                    throw new BusinessException(ResultCode.PARAM_INVALID, "考察方向不能为空");
                }
                if (item.getFocus().trim().length() > 20) {
                    throw new BusinessException(ResultCode.PARAM_INVALID, "单个考察方向不能超过20个字");
                }
                String diff = item.getDifficulty();
                if (!("入门".equals(diff) || "标准".equals(diff) || "进阶".equals(diff))) {
                    throw new BusinessException(ResultCode.PARAM_INVALID, "难度只能是入门、标准或进阶");
                }
            }
        } else {
            // roundPlan 未提供或 null，视为未提供，允许创建
        }

        Interview interview = new Interview();
        interview.setUserId(userId);
        interview.setResumeId(resumeId);
        interview.setStatus(0);
        interview.setQuestionCount(count);   // 未传时缺省 5 题（R4）
        interview.setAnswerFlowVersion(1);   // 合同15：新场次启用服务端顺序流程
        interview.setTargetRole(finalTargetRole);
        if (roundPlan != null) {
            if (resumeId == null && !roundPlan.isEmpty()) {
                roundPlan.get(0).setFocus("无简历开场");
                roundPlan.get(0).setDifficulty("入门");
            }
            for (CreateInterviewDTO.RoundPlanItem item : roundPlan) {
                item.setFocus(item.getFocus() != null ? item.getFocus().trim() : null);
            }
            try {
                interview.setRoundPlan(objectMapper.writeValueAsString(roundPlan));
            } catch (Exception e) {
                throw new BusinessException(ResultCode.BUSINESS_FAIL, "roundPlan 序列化失败");
            }
        }

        interviewMapper.insert(interview); // 落库排队态；insert 回填自增 id，供消息体使用（IdType.AUTO，H1）
        enqueueWithCompensation(interview.getId()); // 投递出题消息（双写补偿收口，retry 重投复用同一发）

        InterviewCreateVO vo = new InterviewCreateVO();
        vo.setInterviewId(interview.getId());
        return vo;
    }



    /** 查询场次详情：仅题目就绪状态附带题目列表（合同06 §2 GET，R1 窗口条款） */
    @Override
    public InterviewDetailVO detail(Long userId, Long interviewId) {
        // 他人或不存在统一 404，不泄露存在性（T8/03 D5 同源语义）
        Interview interview = interviewMapper.selectOne(new LambdaQueryWrapper<Interview>()
                .eq(Interview::getId, interviewId)
                .eq(Interview::getUserId, userId));
        if (interview == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }

        InterviewDetailVO vo = new InterviewDetailVO();
        vo.setId(interview.getId());
        vo.setStatus(interview.getStatus());
        vo.setQuestionCount(interview.getQuestionCount());
        vo.setCreateTime(interview.getCreateTime());
        // sessionMeta 任意状态都回传（合同14）
        InterviewSessionMetaVO meta = new InterviewSessionMetaVO();
        meta.setResumeId(interview.getResumeId());
        // targetRole 回退：数据库值优先，否则从本人简历恢复
        String targetRole = interview.getTargetRole();
        if ((targetRole == null || targetRole.trim().isEmpty()) && interview.getResumeId() != null) {
            try {
                com.itlzy.aiinterview.modules.resume.vo.ResumeDetailVO resume = resumeService.detail(userId, interview.getResumeId());
                if (resume != null && resume.getTargetJob() != null) {
                    targetRole = resume.getTargetJob();
                }
            } catch (Exception e) {
                // 简历不可读则保持 null
            }
        }
        meta.setTargetRole(targetRole);
        // roundPlan 未配置返回 []
        if (interview.getRoundPlan() != null) {
            try {
                List<InterviewSessionMetaVO.RoundPlanItemVO> plan = objectMapper.readValue(
                        interview.getRoundPlan(),
                        objectMapper.getTypeFactory().constructCollectionType(List.class, InterviewSessionMetaVO.RoundPlanItemVO.class)
                );
                meta.setRoundPlan(plan);
            } catch (Exception e) {
                meta.setRoundPlan(new ArrayList<>());
            }
        } else {
            meta.setRoundPlan(new ArrayList<>());
        }
        vo.setSessionMeta(meta);
        if (interview.getStatus() == 1) {
            // 仅进行中状态附带题目，其余状态前端看 status 分流（R1）
            List<InterviewQuestion> allQuestions = questionMapper.selectList(new LambdaQueryWrapper<InterviewQuestion>()
                    .eq(InterviewQuestion::getInterviewId, interviewId)
                    .orderByAsc(InterviewQuestion::getOrderNo)
                    .orderByAsc(InterviewQuestion::getId));

            // 主问题维持 orderNo 顺序；追问树按父子关系读时组装（合同14 §3.1）
            Map<Long, List<InterviewQuestion>> childrenByParent = new java.util.HashMap<>();
            List<InterviewQuestionStateVO> mainItems = new ArrayList<>();
            for (InterviewQuestion q : allQuestions) {
                if (q.getParentQuestionId() != null) {
                    childrenByParent.computeIfAbsent(q.getParentQuestionId(), ignored -> new ArrayList<>()).add(q);
                }
            }
            childrenByParent.values().forEach(children -> children.sort(
                    java.util.Comparator.comparing(InterviewQuestion::getCreateTime,
                                    java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                            .thenComparing(InterviewQuestion::getId)));

            for (InterviewQuestion q : allQuestions) {
                if (q.getParentQuestionId() != null) continue;
                InterviewQuestionStateVO item = new InterviewQuestionStateVO();
                item.setId(q.getId());               // 07 作答端点 /answer/{qid} 的引用键（06 §2 形状漏项补正）
                item.setCategory(q.getCategory());
                item.setDifficulty(q.getDifficulty());
                item.setQuestion(q.getQuestionContent());   // 表长名回 VO 短名
                item.setUserAnswer(q.getUserAnswer());
                item.setScore(q.getScore());
                item.setFollowups(buildInterviewFollowupStates(q.getId(), childrenByParent, 1));
                mainItems.add(item);
            }

            vo.setQuestions(mainItems);
            if (Integer.valueOf(1).equals(interview.getAnswerFlowVersion())) {
                vo.setProgress(InterviewProgressResolver.resolve(allQuestions, followupProperties.getMaxPerInterview()));
            }
        }
        if (interview.getStatus() != 1 || !Integer.valueOf(1).equals(interview.getAnswerFlowVersion())) {
            vo.setProgress(null);
        }

        return vo;
    }

    /** 详情页追问子节点使用封闭 VO，depth 从父链派生（合同14 §3.1、uk_parent） */
    private List<InterviewFollowupStateVO> buildInterviewFollowupStates(
            Long parentId, Map<Long, List<InterviewQuestion>> childrenByParent, int depth) {
        List<InterviewQuestion> children = childrenByParent.get(parentId);
        if (children == null || children.isEmpty()) return new ArrayList<>();

        List<InterviewFollowupStateVO> result = new ArrayList<>(children.size());
        for (InterviewQuestion q : children) {
            InterviewFollowupStateVO item = new InterviewFollowupStateVO();
            item.setId(q.getId());
            item.setQuestion(q.getQuestionContent());
            item.setStrategy(q.getStrategy());
            item.setDepth(depth);
            item.setUserAnswer(q.getUserAnswer());
            item.setScore(q.getScore());
            item.setFollowups(buildInterviewFollowupStates(q.getId(), childrenByParent, depth + 1));
            result.add(item);
        }
        return result;
    }

    /** 重试失败场次：先 CAS 置回排队态再重投消息，顺序不可反（合同06 H5：3→0 返工边） */
    @Override
    public void retry(Long userId, Long id) {
        Interview own = interviewMapper.selectOne(new LambdaQueryWrapper<Interview>()
                .eq(Interview::getId, id)
                .eq(Interview::getUserId, userId));
        if (own == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");   // T8：不泄存在性
        }
        // 仅失败态可通过 CAS，其余状态直接报错（retry 域={3}，T6 防抖）
        int won = interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                .eq(Interview::getId, id)
                .eq(Interview::getStatus, 3)
                .set(Interview::getStatus, 0));
        if (won == 0) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "生成进行中，无需重试");   // code=1，导师 T6 口径非 400
        }
        enqueueWithCompensation(id);   // 重投同一场次 id，消费者见 IN(0,4) 接活
    }

    /** 提交作答并同步评分（合同07 J1，单发约10s） */
    @Override
    public AnswerScoreVO answer(Long userId, Long interviewId, Long questionId, AnswerDTO dto) {
        // 场次归属与状态校验：仅进行中可作答（P5 封卷闸+题目未就绪闸同一处收口）
        Interview own = interviewMapper.selectOne(new LambdaQueryWrapper<Interview>()
                .eq(Interview::getId, interviewId)
                .eq(Interview::getUserId, userId));
        if (own == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        if (own.getStatus() != 1) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "当前场次不可作答");
        }

        // 题目必须属于本场（P3：作答他人题目的 404 三态在此统一）
        InterviewQuestion q = questionMapper.selectOne(new LambdaQueryWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getId, questionId)
                .eq(InterviewQuestion::getInterviewId, interviewId));
        if (q == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }

        // 先落答案并清空旧分（S2：评分窗口绝不出现"新答案旧分数"）
        if (Integer.valueOf(1).equals(own.getAnswerFlowVersion())) {
            q = interviewWriteService.saveAnswer(userId, interviewId, questionId, dto.getAnswer());
        } else {
            questionMapper.update(null, new LambdaUpdateWrapper<InterviewQuestion>()
                    .eq(InterviewQuestion::getId, questionId)
                    .set(InterviewQuestion::getUserAnswer, dto.getAnswer())
                    .set(InterviewQuestion::getScore, null));
            q.setUserAnswer(dto.getAnswer());
        }

        // 调用大模型评分（约 10 秒）；失败走降级边——答案保留、score 留 null（J1）
        ScoringSchema scored;
        try {
            scored = aiService.scoreQuestion(q.getQuestionContent(), q.getDifficulty(), dto.getAnswer());
        } catch (Exception e) {
            log.warn("评分失败，答案已保留待重评 questionId={}", questionId, e);
            // 评分失败显式报错（S13/裁决#30：降级必须明示，不许静默三 null 欺骗客户端）
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "本题评分未成功，可重新提交重评");
        }

        // 评分回写带一致性闸：WHERE user_answer=被评原文（S2），期间重交则 0 行命中丢弃迟到评分（P9 stale 分支）
        // 合同15：版本1另外在场次行锁内检查状态与 score IS NULL，旧流程沿用上面的原文闸。
        int fresh;
        if (Integer.valueOf(1).equals(own.getAnswerFlowVersion())) {
            fresh = interviewWriteService.saveScore(userId, interviewId, questionId, dto.getAnswer(),
                    scored.getScore(), scored.getComment(), scored.getRefAnswer()) ? 1 : 0;
        } else {
            fresh = questionMapper.update(null, new LambdaUpdateWrapper<InterviewQuestion>()
                    .eq(InterviewQuestion::getId, questionId)
                    .eq(InterviewQuestion::getUserAnswer, dto.getAnswer())
                    .set(InterviewQuestion::getScore, scored.getScore())
                    .set(InterviewQuestion::getScoreComment, scored.getComment())
                    .set(InterviewQuestion::getRefAnswer, scored.getRefAnswer()));
        }
        if (fresh == 0) {
            log.warn("stale 评分丢弃 questionId={}", questionId);
            // 静默丢弃会欺骗客户端，改为显式报错（S13 类推）
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "已有更新版作答提交，本次评分结果已作废");
        }

        // 错题（score<=2）入复习队列（合同09 C/B 入队钩子）；内部自吞异常不连坐主链，仅真落库的分数才触发
        reviewService.enqueueIfWrong(userId, q, scored.getScore());

        // 同步返回评分三值（P1 三值同列原子落库的镜像面）
        AnswerScoreVO vo = new AnswerScoreVO();
        vo.setScore(scored.getScore());
        vo.setComment(scored.getComment());
        vo.setRefAnswer(scored.getRefAnswer());
        return vo;
    }

    /** 分页查询本人面试记录（增补一）；按创建时间倒序，次键 id 防翻页漂移（03 D3 同款） */
    @Override
    public PageVO<InterviewListItemVO> page(Long userId, long page, long size, Integer statusFilter) {
        validatePageParams(page, size, statusFilter);
        Page<Interview> mpPage = new Page<>(page, size);
        interviewMapper.selectPage(mpPage, new LambdaQueryWrapper<Interview>()
                .eq(Interview::getUserId, userId)                                    // 只查本人的记录（归属即消失，无越权面）
                .eq(statusFilter != null, Interview::getStatus, statusFilter)        // 🔶c：4 是内部态不对外筛
                .orderByDesc(Interview::getCreateTime)
                .orderByDesc(Interview::getId));


        return PageVO.of(mpPage, this::toInterviewListItemVO);
    }

    /** 分页参数校验（纯函数供单测对拍）：越界文案沿用 03 §2.1 定稿（🔶a 同一事实一个来源） */
    static void validatePageParams(long page, long size, Integer statusFilter) {
        if (size < 1 || size > 50) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "每页条数需在1-50之间");
        }
        if (page < 1) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "页码不能小于1");
        }
        if (statusFilter != null && statusFilter != 1 && statusFilter != 2
                && statusFilter != 3 && statusFilter != 5) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "筛选状态不支持");
        }
    }

    /** 列表行 VO 映射（🔶b 拍板六字段），大字段 summary/report_json 不进列表（03 D4 同款） */
    private InterviewListItemVO toInterviewListItemVO(Interview iv) {
        InterviewListItemVO vo = new InterviewListItemVO();
        vo.setId(iv.getId());
        vo.setStatus(iv.getStatus());
        vo.setQuestionCount(iv.getQuestionCount());
        vo.setOverallScore(iv.getOverallScore());
        vo.setCreateTime(iv.getCreateTime());
        vo.setResumeId(iv.getResumeId());
        vo.setTargetRole(iv.getTargetRole());

        return vo;
    }

    /** 取消未就绪的面试场次（增补二 #48：合法入边={0,4}→5，🔶e 拍板；重复取消幂等 🔶g=A） */
    @Override
    public void cancel(Long userId, Long id) {
        Interview own = interviewMapper.selectOne(new LambdaQueryWrapper<Interview>()
                .eq(Interview::getId, id)
                .eq(Interview::getUserId, userId));
        if (own == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");   // T8：他人/不存在统一 404 不泄存在性
        }
        // 已取消的场次重复取消视为成功（🔶g=A：目标终态唯一，双击/重试与首调同结果）
        if (own.getStatus() == 5) {
            return;
        }
        if (own.getStatus() == 2) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "本场已交卷，无法取消");
        }
        if (own.getStatus() == 1) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "场次进行中，不可取消");   // 🔶e 论证①：题目已就绪，出口是作答/交卷
        }
        if (own.getStatus() == 3) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "生成失败场次不可取消");   // 🔶e 论证②：retry 域={3}，cancel 不入域
        }
        // 归属与状态条件同一条 CAS（#48），置为已取消；0 行命中=状态已被并发迁移；取消时刻=update_time（两代制 DB 钟自维护）
        int won = interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                .eq(Interview::getId, id)
                .eq(Interview::getUserId, userId)
                .in(Interview::getStatus, 0, 4)
                .set(Interview::getStatus, 5));
        if (won == 0) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "当前状态不可取消");
        }
    }

    /** 交卷：置为已交卷并投递报告生成消息（合同07 J3，兑现 06 §1 预埋的 1→2 边） */
    @Override
    public void finish(Long userId, Long id) {
        Interview own = interviewMapper.selectOne(new LambdaQueryWrapper<Interview>()
                .eq(Interview::getId, id).eq(Interview::getUserId, userId));
        if (own == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        if (Integer.valueOf(1).equals(own.getAnswerFlowVersion())) {
            interviewWriteService.finishSequential(userId, id);
        } else {
            // 仅进行中可交卷，CAS 防抖与 retry 同构（06 §1 预埋边）
            int won = interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                    .eq(Interview::getId, id)
                    .eq(Interview::getStatus, 1)
                    .set(Interview::getStatus, 2));
            if (won == 0) {
                throw new BusinessException(ResultCode.BUSINESS_FAIL, "已交卷或场次未完成，请勿重复提交");
            }
        }
        enqueueReport(id);   // 投递报告生成消息
    }

    /** 合同15：推进当前已评分节点，由流程控制器统一执行追问决策。 */
    @Override
    public InterviewAdvanceVO advance(Long userId, Long interviewId, Long questionId) {
        Interview interview = interviewMapper.selectOne(new LambdaQueryWrapper<Interview>()
                .eq(Interview::getId, interviewId)
                .eq(Interview::getUserId, userId));
        if (interview == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        if (interview.getStatus() != 1) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "已交卷，不可推进");
        }
        if (!Integer.valueOf(1).equals(interview.getAnswerFlowVersion())) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "当前场次不支持自动推进");
        }
        InterviewQuestion parent = questionMapper.selectOne(new LambdaQueryWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getId, questionId)
                .eq(InterviewQuestion::getInterviewId, interviewId));
        if (parent == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        if (parent.getScore() == null) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "该题尚未判分，无法推进");
        }
        InterviewQuestion existing = questionMapper.selectOne(new LambdaQueryWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getInterviewId, interviewId)
                .eq(InterviewQuestion::getParentQuestionId, questionId));
        if (existing != null) {
            return advanceFollowupResult(existing, interviewId);
        }

        List<InterviewQuestion> questions = questionMapper.selectList(new LambdaQueryWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getInterviewId, interviewId)
                .orderByAsc(InterviewQuestion::getOrderNo)
                .orderByAsc(InterviewQuestion::getId));
        int depth = questionDepth(parent, questions);
        FollowupStrategy strategy = FollowupDecision.decide(parent.getScore(), depth);
        if (strategy.isStop() || countFollowups(questions) >= followupProperties.getMaxPerInterview()) {
            InterviewProgressVO progress = InterviewProgressResolver.resolve(
                    questions, followupProperties.getMaxPerInterview());
            InterviewAdvanceVO result = new InterviewAdvanceVO();
            result.setAction(progress.getActiveQuestionId() == null ? "COMPLETE" : "ADVANCE_MAIN");
            result.setProgress(progress);
            return result;
        }
        InterviewProgressVO progress = InterviewProgressResolver.resolve(
                questions, followupProperties.getMaxPerInterview());
        if (!"FOLLOWUP_DECISION".equals(progress.getPhase())
                || !questionId.equals(progress.getActiveQuestionId())) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "请先完成当前问题");
        }

        FollowupVO followup = followupService.generateAutomatic(userId, interviewId, questionId);
        InterviewAdvanceVO result = new InterviewAdvanceVO();
        result.setAction("ASK_FOLLOWUP");
        result.setFollowup(followup);
        List<InterviewQuestion> latest = questionMapper.selectList(new LambdaQueryWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getInterviewId, interviewId)
                .orderByAsc(InterviewQuestion::getOrderNo)
                .orderByAsc(InterviewQuestion::getId));
        result.setProgress(InterviewProgressResolver.resolve(latest, followupProperties.getMaxPerInterview()));
        return result;
    }

    private InterviewAdvanceVO advanceFollowupResult(InterviewQuestion child, Long interviewId) {
        InterviewAdvanceVO result = new InterviewAdvanceVO();
        result.setAction("ASK_FOLLOWUP");
        FollowupVO followup = new FollowupVO();
        followup.setQuestionId(child.getId());
        followup.setQuestion(child.getQuestionContent());
        followup.setStrategy(child.getStrategy());
        followup.setSource(child.getSource());
        followup.setDepth(questionDepth(child, questionMapper.selectList(new LambdaQueryWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getInterviewId, interviewId))));
        result.setFollowup(followup);
        List<InterviewQuestion> latest = questionMapper.selectList(new LambdaQueryWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getInterviewId, interviewId)
                .orderByAsc(InterviewQuestion::getOrderNo)
                .orderByAsc(InterviewQuestion::getId));
        result.setProgress(InterviewProgressResolver.resolve(latest, followupProperties.getMaxPerInterview()));
        return result;
    }

    private int questionDepth(InterviewQuestion question, List<InterviewQuestion> questions) {
        Map<Long, InterviewQuestion> byId = questions.stream()
                .collect(Collectors.toMap(InterviewQuestion::getId, item -> item));
        int depth = 0;
        InterviewQuestion current = question;
        while (current.getParentQuestionId() != null) {
            current = byId.get(current.getParentQuestionId());
            if (current == null) {
                throw new BusinessException(ResultCode.BUSINESS_FAIL, "追问链数据异常，请反馈");
            }
            depth++;
        }
        return depth;
    }

    private long countFollowups(List<InterviewQuestion> questions) {
        return questions.stream().filter(question -> question.getParentQuestionId() != null).count();
    }

    /** 查询报告：按报告生成状态分级返回（合同07 §2） */
    @Override
    public ReportVO getReport(Long userId, Long interviewId) {
        Interview iv = interviewMapper.selectOne(new LambdaQueryWrapper<Interview>()
                .eq(Interview::getId, interviewId).eq(Interview::getUserId, userId));
        if (iv == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");   // 06 归属三态
        }
        // 未交卷不能查报告（P6 交卷门，分母保护）
        if (iv.getStatus() != 2) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "请先交卷生成报告");
        }
        // 未就绪只回报告状态，前端据此轮询；就绪时返回完整快照（report_json 是消费者拼好的完整快照，GET 零计算——J1 存储面）
        if (iv.getReportStatus() != 2 || iv.getReportJson() == null) {
            ReportVO shell = new ReportVO();
            shell.setReportStatus(iv.getReportStatus());
            return shell;
        }
        try {
            ReportVO vo = objectMapper.readValue(iv.getReportJson(), ReportVO.class);
            vo.setReportStatus(2);
            attachFollowups(interviewId, vo);   // 增补三：读时富化追问树，快照零改动
            return vo;
        } catch (Exception e) {
            // 快照损坏时引导用户重新生成（S9：脏报告永不入库，理论读不炸——防御不吞）
            log.error("report_json 反序列化失败 interviewId={}", interviewId, e);
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "报告数据异常，请点击重新生成");
        }
    }

    /** 报告主题行挂追问树（增补三）：读时富化不改 report_json 快照，overall 物理不动=§3.1 分母闸/X6 逐分不差；
     *  无追问为空数组（RF2 口径）；depth 沿父链派生不落库（10 反幽灵判例） */
    private void attachFollowups(Long interviewId, ReportVO vo) {
        if (vo.getDetails() == null || vo.getDetails().isEmpty()) {
            return;
        }
        List<InterviewQuestion> followupRows = questionMapper.selectList(new LambdaQueryWrapper<InterviewQuestion>()
                .eq(InterviewQuestion::getInterviewId, interviewId)
                .isNotNull(InterviewQuestion::getParentQuestionId)
                .orderByAsc(InterviewQuestion::getId));
        if (followupRows.isEmpty()) {
            vo.getDetails().forEach(d -> d.setFollowups(List.of()));
            return;
        }
        Map<Long, List<InterviewQuestion>> byParent = followupRows.stream()
                .collect(Collectors.groupingBy(InterviewQuestion::getParentQuestionId));
        vo.getDetails().forEach(d -> d.setFollowups(buildFollowupChildren(d.getId(), byParent, 1)));
    }

    /** 递归组装追问树：uk_parent 一父至多一子，叶子返回空数组（RF2 口径） */
    static List<ReportFollowupVO> buildFollowupChildren(Long parentId,
                                                         Map<Long, List<InterviewQuestion>> byParent,
                                                         int depth) {
        List<InterviewQuestion> children = byParent.get(parentId);
        if (children == null || children.isEmpty()) {
            return List.of();
        }
        List<ReportFollowupVO> result = new ArrayList<>();
        for (InterviewQuestion q : children) {
            ReportFollowupVO f = new ReportFollowupVO();
            f.setId(q.getId());
            f.setQuestion(q.getQuestionContent());   // VO 短名映射表的长名
            f.setStrategy(q.getStrategy());          // 中文三值字面直出（🔶j，#60 禁翻译层）
            f.setDepth(depth);
            f.setScore(q.getScore());
            f.setScoreComment(q.getScoreComment());
            f.setUserAnswer(q.getUserAnswer());
            f.setFollowups(buildFollowupChildren(q.getId(), byParent, depth + 1));
            result.add(f);
        }
        return result;
    }

    /** 手动重新生成报告（S4 防抖） */
    @Override
    public void rebuildReport(Long userId, Long interviewId) {
        Interview iv = interviewMapper.selectOne(new LambdaQueryWrapper<Interview>()
                .eq(Interview::getId, interviewId).eq(Interview::getUserId, userId));
        if (iv == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        if (iv.getStatus() != 2) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "请先交卷生成报告");
        }
        // 生成中(1)防抖（S4）；IN(0,2,3) 里的 0 救"CAS 后 XADD 前崩溃"的孤魂——report 链无 outbox，rebuild 是唯一救路，重复投由消费者抢单 CAS IN(0,1) 幂等兜底
        int won = interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                .eq(Interview::getId, interviewId)
                .in(Interview::getReportStatus, 0, 2, 3)
                .set(Interview::getReportStatus, 0));
        if (won == 0) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "报告正在生成中，无需重复操作");
        }
        enqueueReport(interviewId);
    }

    /** 投递报告生成消息（S4：交卷与 rebuild 共用同一条 XADD+补偿边）；失败→0→3 补偿，rebuild 是合法自救入口 */
    private void enqueueReport(Long interviewId) {
        try {
            redisTemplate.opsForStream().add(
                    InterviewStream.REPORT_STREAM_KEY,
                    Map.of("interviewId", String.valueOf(interviewId)),
                    RedisStreamCommands.XAddOptions.maxlen(InterviewStream.MAX_LEN)
                            .approximateTrimming(true));
        } catch (Exception e) {
            log.error("报告XADD失败，report_status置3待rebuild interviewId={}", interviewId, e);
            interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                    .eq(Interview::getId, interviewId)
                    .eq(Interview::getReportStatus, 0)
                    .set(Interview::getReportStatus, 3));
            throw new BusinessException(ResultCode.SERVER_ERROR, "系统繁忙，请稍后重试");
        }
    }

    /** 补投兜底（R7 v1.2 裁决：事务性发件箱）：每 60 秒扫 status=0 且 stale 的行重投，不改状态不碰状态机边；
     *  与 retry 分工=retry 用户动作救"失败(3→0)"、补投系统动作救"丢失(0)"；重复消息由消费者抢单 CAS+先删后插幂等去重 */
    @Scheduled(fixedDelay = 60_000)
    public void outboxResend() {
        List<Interview> orphans = interviewMapper.selectList(new LambdaQueryWrapper<Interview>()
                .eq(Interview::getStatus, 0)
                .lt(Interview::getUpdateTime, LocalDateTime.now().minusSeconds(60)));
        for (Interview o : orphans) {
            log.info("发件箱补投：status=0 且 60s 无动静的孤魂行 re-enqueue interviewId={}", o.getId());
            try {
                enqueueWithCompensation(o.getId());
            } catch (Exception e) {
                // 单行失败不炸整批（R7）：内部已补偿为失败态，继续救下一行
                log.warn("发件箱补投失败（内部已补偿为失败态）interviewId={}", o.getId());
            }
        }
    }

    /** 投递出题消息（R4：XADD 带 MAXLEN~）；双写无分布式事务，XADD 失败→就地翻 3 不留永远排队的孤魂（决策③，F 组演练验真） */
    private void enqueueWithCompensation(Long interviewId) {
        try {
            redisTemplate.opsForStream().add(
                    InterviewStream.STREAM_KEY,
                    Map.of("interviewId", String.valueOf(interviewId)),   // H1：线索不是行李，只带场次 id
                    RedisStreamCommands.XAddOptions.maxlen(InterviewStream.MAX_LEN)
                            .approximateTrimming(true));
        } catch (Exception e) {
            log.error("XADD失败，场次回滚为失败态 interviewId={}", interviewId, e);
            // 翻 3 也走状态机边（WHERE 带前置状态），不是裸 UPDATE
            interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                    .eq(Interview::getId, interviewId)
                    .eq(Interview::getStatus, 0)
                    .set(Interview::getStatus, 3));
            throw new BusinessException(ResultCode.SERVER_ERROR, "系统繁忙，请稍后重试");
        }
    }
}
