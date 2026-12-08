package com.itlzy.aiinterview.modules.interview.async;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.itlzy.aiinterview.modules.interview.async.InterviewStream;
import com.itlzy.aiinterview.modules.interview.entity.Interview;
import com.itlzy.aiinterview.modules.interview.entity.InterviewQuestion;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewMapper;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewQuestionMapper;
import com.itlzy.aiinterview.modules.ai.service.AiService;
import com.itlzy.aiinterview.modules.interview.ScoreCalculator;
import com.itlzy.aiinterview.modules.ai.vo.ReportDimensionVO;
import com.itlzy.aiinterview.modules.ai.vo.ReportImprovementVO;
import com.itlzy.aiinterview.modules.ai.vo.ReportStrengthVO;
import com.itlzy.aiinterview.modules.interview.vo.ReportSessionMetaVO;
import com.itlzy.aiinterview.modules.knowledgebase.dao.KnowledgeSearchDao;
import com.itlzy.aiinterview.modules.ai.vo.ReportSchema;
import com.itlzy.aiinterview.modules.interview.vo.ReportDetailVO;
import com.itlzy.aiinterview.modules.interview.vo.ReportVO;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** 报告消费者（合同07 J3）：06 四件套复刻卷，只换 REPORT_* 三常量；AI 两段+Java 本地拼装（golden rule：模型不算数）。
 *  @author 林子阳 */
@Component
public class InterviewReportConsumer {

    private static final Logger log = LoggerFactory.getLogger(InterviewReportConsumer.class);

    private final StringRedisTemplate redisTemplate;
    private final InterviewMapper interviewMapper;
    private final InterviewQuestionMapper questionMapper;
    private final AiService aiService;
    private final ObjectMapper objectMapper;
    private final KnowledgeSearchDao knowledgeSearchDao;

    public InterviewReportConsumer(StringRedisTemplate redisTemplate,
                                   InterviewMapper interviewMapper,
                                   InterviewQuestionMapper questionMapper,
                                   AiService aiService,
                                   ObjectMapper objectMapper,
                                   KnowledgeSearchDao knowledgeSearchDao) {
        this.redisTemplate = redisTemplate;
        this.interviewMapper = interviewMapper;
        this.questionMapper = questionMapper;
        this.aiService = aiService;
        this.objectMapper = objectMapper;
        this.knowledgeSearchDao = knowledgeSearchDao;
    }

    @PostConstruct
    public void init() {
        ensureGroup();   // 先组后账行序锁死（NOGROUP 血案家法）
        recoverOwnPel();
    }

    // 以下 ensureGroup/recoverOwnPel/poll/sweep 四法与 InterviewGenConsumer 逐行同构，仅换键名与消费组三常量

    /** 创建报告消费组 */
    public void ensureGroup() {
        try {
            redisTemplate.opsForStream().createGroup(
                    InterviewStream.REPORT_STREAM_KEY, ReadOffset.from("0"), InterviewStream.REPORT_GROUP);
            log.info("报告消费组已创建 group={} stream={}", InterviewStream.REPORT_GROUP, InterviewStream.REPORT_STREAM_KEY);
        } catch (Exception e) {
            if (InterviewGenConsumer.causeContains(e, "BUSYGROUP")) {
                log.info("报告消费组已存在（BUSYGROUP 幂等信号，忽略）");
            } else {
                log.warn("报告消费组创建失败（非 BUSYGROUP），不抛出——运行期由 poll 自愈兜底", e);
            }
        }
    }

    /** 恢复模式：重发自己名下未 ACK 的挂账 */
    public void recoverOwnPel() {
        List<MapRecord<String, Object, Object>> pending = redisTemplate.opsForStream().read(
                Consumer.from(InterviewStream.REPORT_GROUP, InterviewStream.REPORT_CONSUMER),
                StreamReadOptions.empty().count(10),
                StreamOffset.create(InterviewStream.REPORT_STREAM_KEY, ReadOffset.from("0")));
        if (pending != null && !pending.isEmpty()) {
            log.info("报告恢复模式：认领自己名下 {} 条挂账", pending.size());
            pending.forEach(this::process);
        }
    }

    /** 每秒轮询取一条消息消费；消费组丢失时自愈重建 */
    @Scheduled(fixedDelay = 1000)
    public void poll() {
        try {
            List<MapRecord<String, Object, Object>> msgs = redisTemplate.opsForStream().read(
                    Consumer.from(InterviewStream.REPORT_GROUP, InterviewStream.REPORT_CONSUMER),
                    StreamReadOptions.empty().count(1),
                    StreamOffset.create(InterviewStream.REPORT_STREAM_KEY, ReadOffset.lastConsumed()));
            if (msgs != null) {
                msgs.forEach(this::process);
            }
        } catch (Exception e) {
            if (InterviewGenConsumer.causeContains(e, "NOGROUP")) {
                if (Boolean.TRUE.equals(redisTemplate.hasKey(InterviewStream.REPORT_STREAM_KEY))) {
                    log.warn("报告消费组丢失（key存在但组没了），自愈重建");
                    ensureGroup();
                }
            } else {
                log.error("报告轮询异常", e);
            }
        }
    }

    /** 每 5 分钟把闲置超过 600 秒的挂账夺回重投 */
    @Scheduled(fixedDelay = 300_000)
    public void sweep() {
        PendingMessages all = redisTemplate.opsForStream()
                .pending(InterviewStream.REPORT_STREAM_KEY, InterviewStream.REPORT_GROUP, Range.unbounded(), 100);
        if (all.isEmpty()) {
            return;
        }
        RecordId[] ids = new RecordId[all.size()];
        for (int i = 0; i < all.size(); i++) {
            ids[i] = all.get(i).getId();
        }
        List<MapRecord<String, Object, Object>> claimed = redisTemplate.opsForStream()
                .claim(InterviewStream.REPORT_STREAM_KEY, InterviewStream.REPORT_GROUP,
                        InterviewStream.REPORT_CONSUMER, java.time.Duration.ofSeconds(600), ids);
        if (!claimed.isEmpty()) {
            log.info("报告清扫夺回 {} 条僵尸消息", claimed.size());
            claimed.forEach(this::process);
        }
    }

    /** 单条消息的一生（报告版）：⓪阈值闸 → ①抢单 → ②查题单 → ③AI两段 → ④本地拼装 → ⑤CAS 1→2 → ACK */
    private void process(MapRecord<String, Object, Object> msg) {
        Long interviewId = Long.valueOf(String.valueOf(msg.getValue().get("interviewId")));

        // ⓪ H4 复刻：delivery≥3 处死 report_status 1→3 + 毒消息也 ACK（死信边带前置状态+判行数）
        PendingMessages detail = redisTemplate.opsForStream()
                .pending(InterviewStream.REPORT_STREAM_KEY, InterviewStream.REPORT_GROUP,
                        Range.just(msg.getId().toString()), 1);
        long deliveries = detail.isEmpty() ? 1 : detail.get(0).getTotalDeliveryCount();
        if (deliveries >= 3) {
            int dead = interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                    .eq(Interview::getId, interviewId)
                    .eq(Interview::getReportStatus, 1)
                    .set(Interview::getReportStatus, 3));
            if (dead == 1) {
                log.error("报告毒消息处死 interviewId={} deliveryCount={} 消息ID={}",
                        interviewId, deliveries, msg.getId().toString());
            } else {
                log.warn("报告毒消息销案：行状态非1未落死信，仍ACK结案 interviewId={}", interviewId);
            }
            redisTemplate.opsForStream().acknowledge(
                    InterviewStream.REPORT_STREAM_KEY, InterviewStream.REPORT_GROUP, msg.getId());
            return;
        }

        // ① 抢单 CAS IN(0,1)→1（R6 平移：0=首抢，1=接管死者现场——rebuild 重投不烧双份钱的凭据）
        int won = interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                .eq(Interview::getId, interviewId)
                .in(Interview::getReportStatus, 0, 1)
                .set(Interview::getReportStatus, 1));
        if (won == 0) {   // 已就绪(2)/已处死(3)——活不归我干，ACK 结案（H3 抢输者纪律）
            redisTemplate.opsForStream().acknowledge(
                    InterviewStream.REPORT_STREAM_KEY, InterviewStream.REPORT_GROUP, msg.getId());
            return;
        }

        try {
            // ② 题单=唯一材料源（H1 读时语义：开工瞬间查库，重生成自动吃最新分数）
            List<InterviewQuestion> questions = questionMapper.selectList(
                    new LambdaQueryWrapper<InterviewQuestion>()
                            .eq(InterviewQuestion::getInterviewId, interviewId)
                            .orderByAsc(InterviewQuestion::getOrderNo));
            // 合同10 D 四分口径总闸：mainQuestions=算术面（分母/计数/明细物理排除追问），questions 全量只喂叙事面——ScoreCalculator 纯函数零改动
            List<InterviewQuestion> mainQuestions = questions.stream()
                    .filter(q -> q.getParentQuestionId() == null).toList();

            // ③ 过滤已作答主问题（合同13：无答案不调用模型）；Java 组装 sessionMeta/总分/明细
            List<InterviewQuestion> answeredMains = mainQuestions.stream()
                    .filter(q -> q.getUserAnswer() != null && !q.getUserAnswer().isBlank())
                    .toList();

            ReportSchema schema;
            if (answeredMains.isEmpty()) {
                // 合同13：无已提交主问题答案时，headline=null、dimensions=null、优势和改进项为空数组
                schema = new ReportSchema();
                schema.setSummary("本场未提交有效作答，暂无整体评价。");
                schema.setHeadline(null);
                schema.setWeakPoints(List.of());
                schema.setDimensions(null);
                schema.setStrengths(List.of());
                schema.setImprovements(List.of());
            } else {
                schema = aiService.generateReport(questions);
            }

            // ④ Java 本地拼装（J3 golden rule：模型不算数——算术全在这十行里）
            ReportVO vo = new ReportVO();
            vo.setSummary(schema.getSummary());
            vo.setWeakPoints(schema.getWeakPoints());
            vo.setOverallScore(ScoreCalculator.computeOverallScore(mainQuestions));   // J4 三条款已兑；X6 分母闸=入参物理不含追问行
            vo.setTotalCount(mainQuestions.size());
            vo.setScoredCount((int) mainQuestions.stream().filter(q -> q.getScore() != null).count());  // J4"已评4题"
            Interview interview = interviewMapper.selectById(interviewId);
            ReportSessionMetaVO meta = new ReportSessionMetaVO();
            meta.setResumeId(interview.getResumeId());
            meta.setTargetJob(interview.getTargetRole());
            meta.setCreateTime(interview.getCreateTime() != null ? interview.getCreateTime().toString() : null);
            vo.setSessionMeta(meta);

            vo.setHeadline(schema.getHeadline());

            if (vo.getScoredCount() != null && vo.getScoredCount() >= 3) {
                vo.setDimensions(schema.getDimensions());
            } else {
                vo.setDimensions(null);
            }

            vo.setStrengths(schema.getStrengths() != null ? schema.getStrengths() : List.of());
            vo.setImprovements(schema.getImprovements() != null ? schema.getImprovements() : List.of());

            List<ReportDetailVO> details = new ArrayList<>();
            for (InterviewQuestion q : mainQuestions) {
                ReportDetailVO d = new ReportDetailVO();
                d.setId(q.getId());
                d.setCategory(q.getCategory());
                d.setDifficulty(q.getDifficulty());
                d.setQuestion(q.getQuestionContent());
                d.setUserAnswer(q.getUserAnswer());
                d.setScore(q.getScore());
                d.setScoreComment(q.getScoreComment());

                List<String> tags = resolveTags(q);
                d.setTags(tags != null ? tags : List.of());

                details.add(d);
            }
            vo.setDetails(details);

            // ⑤ 落库：完整快照进 report_json + overall_score/summary 独立列冗余；CAS 1→2 带前置状态——脏报告走不到这（S9：③炸就抛不 serialize）
            String json = objectMapper.writeValueAsString(vo);
            int done = interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                    .eq(Interview::getId, interviewId)
                    .eq(Interview::getReportStatus, 1)
                    .set(Interview::getReportJson, json)
                    .set(Interview::getOverallScore, vo.getOverallScore())
                    .set(Interview::getSummary, vo.getSummary())
                    .set(Interview::getReportStatus, 2));
            if (done == 0) {
                log.error("报告回写边丢失（行已非1，黑天鹅：手改库等），不ACK留PEL interviewId={}", interviewId);
                return;
            }

            // ⑥ 活干完才 ACK（H2 账本销案）
            redisTemplate.opsForStream().acknowledge(
                    InterviewStream.REPORT_STREAM_KEY, InterviewStream.REPORT_GROUP, msg.getId());
            log.info("报告完成 interviewId={} 总分={} 已评{}/{}题 delivery={}",
                    interviewId, vo.getOverallScore(), vo.getScoredCount(), vo.getTotalCount(), deliveries);

        } catch (Exception e) {
            // 失败边：不 ACK、不回翻——留 1 等 sweep 夺回重投（三次到阈值见⓪），与 gen 消费者同款哲学
            log.error("报告生成失败，消息留PEL待重投 interviewId={}", interviewId, e);
        }
    }

    private List<String> resolveTags(InterviewQuestion q) {
        // 优先精确读取 kbQuestionId 对应 approved 题库行
        if (q.getKbQuestionId() != null) {
            try {
                KnowledgeSearchDao.KbItem item = knowledgeSearchDao.selectById(q.getKbQuestionId());
                if (item != null && item.getTags() != null && !item.getTags().isEmpty()) {
                    List<String> filtered = item.getTags().stream()
                            .filter(t -> t != null && t.length() >= 1 && t.length() <= 32)
                            .distinct().limit(6).toList();
                    if (!filtered.isEmpty()) {
                        return filtered;
                    }
                    log.info("标签精确匹配长度过滤后为空 questionId={} kbQuestionId={}", q.getId(), q.getKbQuestionId());
                    return List.of();
                }
                log.info("标签精确匹配无结果 questionId={} kbQuestionId={}", q.getId(), q.getKbQuestionId());
                return List.of();
            } catch (Exception e) {
                // 精确读取失败不阻断，标签返回 []
                log.warn("精确标签读取失败 questionId={} kbQuestionId={}", q.getId(), q.getKbQuestionId(), e);
                return List.of();
            }
        }

        // 无 kbQuestionId：embedding 检索同 category 的 approved 题库行
        try {
            String vector = aiService.embed(q.getQuestionContent());
            if (vector != null) {
                List<KnowledgeSearchDao.KbItem> results = knowledgeSearchDao.search(vector, null);
                if (results == null || results.isEmpty()) {
                    log.info("标签 embedding 检索返回空结果 questionId={}", q.getId());
                    return List.of();
                }
                for (KnowledgeSearchDao.KbItem item : results) {
                    if (item.getCategory() != null && item.getCategory().equals(q.getCategory())
                            && item.getTags() != null && !item.getTags().isEmpty()) {
                        List<String> filtered = item.getTags().stream()
                            .filter(t -> t != null && t.length() >= 1 && t.length() <= 32)
                            .distinct().limit(6).toList();
                        if (!filtered.isEmpty()) {
                            return filtered;
                        }
                        log.info("标签 embedding 匹配但长度过滤后为空 questionId={}", q.getId());
                        return List.of();
                    }
                }
                log.info("标签 embedding 检索无同类别匹配 questionId={}", q.getId());
                return List.of();
            }
            log.info("标签 embedding 返回 null vector questionId={}", q.getId());
            return List.of();
        } catch (Exception e) {
            log.warn("标签 embedding 检索失败 questionId={}", q.getId(), e);
        }
        // 检索失败或无匹配 → 返回 []
        return List.of();
    }
}
