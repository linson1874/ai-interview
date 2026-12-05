package com.itlzy.aiinterview.modules.interview.async;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.itlzy.aiinterview.modules.interview.async.InterviewStream;
import com.itlzy.aiinterview.modules.interview.dto.CreateInterviewDTO;
import com.itlzy.aiinterview.modules.ai.dto.GenerateDTO;
import com.itlzy.aiinterview.modules.interview.entity.Interview;
import com.itlzy.aiinterview.modules.interview.entity.InterviewQuestion;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewMapper;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewQuestionMapper;
import com.itlzy.aiinterview.modules.ai.service.AiService;
import com.itlzy.aiinterview.modules.review.service.ReviewService;
import com.itlzy.aiinterview.modules.ai.vo.QuestionItemVO;
import com.itlzy.aiinterview.modules.ai.vo.QuestionsVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/** 出题消费者（合同06 工单③）：从 Redis Stream 串行消费出题任务，失败自动重投、毒消息判死。
 *  @author 林子阳 */
@Component
public class InterviewGenConsumer {

    private static final Logger log = LoggerFactory.getLogger(InterviewGenConsumer.class);

    private final StringRedisTemplate redisTemplate;
    private final InterviewMapper interviewMapper;
    private final InterviewQuestionMapper questionMapper;
    private final AiService aiService;
    private final ReviewService reviewService;
    private final ObjectMapper objectMapper;

    public InterviewGenConsumer(StringRedisTemplate redisTemplate,
                                InterviewMapper interviewMapper,
                                InterviewQuestionMapper questionMapper,
                                AiService aiService,
                                ReviewService reviewService,
                                ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.interviewMapper = interviewMapper;
        this.questionMapper = questionMapper;
        this.aiService = aiService;
        this.reviewService = reviewService;
        this.objectMapper = objectMapper;
    }

    /** 启动编排：先建组再认领自己 PEL 挂账（NOGROUP 血案 2026-11-09：同类多 @PostConstruct 执行顺序 JVM 不保证，收口单方法行序编排） */
    @PostConstruct
    public void init() {
        ensureGroup();
        recoverOwnPel();
    }

    /** 沿 cause 链查找关键字（案#21 异常身份证口径）：Lettuce 业务错误（BUSYGROUP/NOGROUP）被包装在根因里，顶层 message 查不到 */
    static boolean causeContains(Throwable e, String token) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (String.valueOf(t.getMessage()).contains(token)) {
                return true;
            }
        }
        return false;
    }

    /** 创建消费组（H2：from("0") 从头投递）；v1.2 微瑕①：catch 只认 BUSYGROUP 真幂等信号，其余失败仅记日志由 poll NOGROUP 自愈兑底 */
    public void ensureGroup() {
        try {
            redisTemplate.opsForStream().createGroup(
                    InterviewStream.STREAM_KEY, ReadOffset.from("0"), InterviewStream.GROUP);
            log.info("消费组已创建 group={} stream={}", InterviewStream.GROUP, InterviewStream.STREAM_KEY);
        } catch (Exception e) {
            if (causeContains(e, "BUSYGROUP")) {
                log.info("消费组已存在（BUSYGROUP 幂等信号，忽略）");
            } else {
                log.warn("消费组创建失败（非 BUSYGROUP，启动时 key 可能还不存在），不抛出——运行期由 poll 自愈重建", e);
            }
        }
    }

    /** 恢复模式（H2）：接新活前先重发自己名下未 ACK 的挂账，offset="0" 而非 ">"；由 init 编排在 ensureGroup 之后 */
    public void recoverOwnPel() {
        List<MapRecord<String, Object, Object>> pending = redisTemplate.opsForStream().read(
                Consumer.from(InterviewStream.GROUP, InterviewStream.CONSUMER),
                StreamReadOptions.empty().count(10),
                StreamOffset.create(InterviewStream.STREAM_KEY, ReadOffset.from("0")));
        if (pending != null && !pending.isEmpty()) {
            log.info("恢复模式：认领自己名下 {} 条挂账", pending.size());
            pending.forEach(this::process);
        }
    }

    /** 正常消费（H2 串行，count=1 一次干一件事）；NOGROUP 自愈：组随 key 死，不依赖未验货的 MKSTREAM，等生产侧造出 key 下轮自然建组 */
    @Scheduled(fixedDelay = 1000)
    public void poll() {
        try {
            List<MapRecord<String, Object, Object>> msgs = redisTemplate.opsForStream().read(
                    Consumer.from(InterviewStream.GROUP, InterviewStream.CONSUMER),
                    StreamReadOptions.empty().count(1),
                    StreamOffset.create(InterviewStream.STREAM_KEY, ReadOffset.lastConsumed()));  // lastConsumed = ">"
            if (msgs != null) {
                msgs.forEach(this::process);
            }
        } catch (Exception e) {
            if (causeContains(e, "NOGROUP")) {
                if (Boolean.TRUE.equals(redisTemplate.hasKey(InterviewStream.STREAM_KEY))) {
                    log.warn("消费组丢失（key存在但组没了），自愈重建");
                    ensureGroup();
                }
                // key 也不存在：无流可消，静默等生产侧把 key 建出来
            } else {
                log.error("轮询异常", e);   // 其他异常只记日志，不中断调度
            }
        }
    }

    /** 单条消息的一生：阈值闸 → 抢单 → 取数 → AI → 先删后插 → 4→1 → ACK */
    private void process(MapRecord<String, Object, Object> msg) {
        Long interviewId = Long.valueOf(String.valueOf(msg.getValue().get("interviewId")));

        // ⓪ H4 阈值闸：delivery≥3 判为毒消息，置为失败态并 ACK 结案
        PendingMessages detail = redisTemplate.opsForStream()
                .pending(InterviewStream.STREAM_KEY, InterviewStream.GROUP,
                        Range.just(msg.getId().toString()), 1);
        long deliveries = detail.isEmpty() ? 1
                : detail.get(0).getTotalDeliveryCount();
        if (deliveries >= 3) {
            // v1.2 微瑕②：死信边判影响行数，行不在 4（已被 retry 救走/已处死）时不虚报"处死"；WHERE status=4 为合同原文
            int dead = interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                    .eq(Interview::getId, interviewId)
                    .eq(Interview::getStatus, 4)
                    .set(Interview::getStatus, 3));   // 死信边
            if (dead == 1) {
                log.error("毒消息处死 interviewId={} deliveryCount={} 消息ID={}",
                        interviewId, deliveries, msg.getId().toString());
            } else {
                log.warn("毒消息销案：行状态非4未落死信，仍ACK结案 interviewId={} 消息ID={}",
                        interviewId, msg.getId().toString());
            }
            redisTemplate.opsForStream().acknowledge(
                    InterviewStream.STREAM_KEY, InterviewStream.GROUP, msg.getId());
            return;
        }

        // ① 抢单 CAS（R6 v1.2 裁决）：IN(0,4)——0 首抢，4 接管死者现场；三柱=单线程串行/min-idle>最坏处理时长/先删后插收敛；扩容红线：加线程前必须换 update_time 租约式 CAS
        int won = interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                .eq(Interview::getId, interviewId)
                .in(Interview::getStatus, 0, 4)
                .set(Interview::getStatus, 4));
        if (won == 0) {   // H3：活已有人干完/场次不存在，抢输必须 ACK 结案
            redisTemplate.opsForStream().acknowledge(
                    InterviewStream.STREAM_KEY, InterviewStream.GROUP, msg.getId());
            return;
        }

        try {
            // ② 读场次取数（H1+03 脚本闭环：count 的旅行终点从列里取，不在消息体）
            Interview interview = interviewMapper.selectById(interviewId);

            // ③ 复用 Day8 出题漏斗（直调 Service，DTO 校验不参与）
            GenerateDTO gen = new GenerateDTO();
            gen.setResumeId(interview.getResumeId());
            gen.setCount(interview.getQuestionCount());
            gen.setTargetRole(interview.getTargetRole());
            if (interview.getRoundPlan() != null) {
                try {
                    List<GenerateDTO.RoundPlanItem> plan = objectMapper.readValue(
                            interview.getRoundPlan(),
                            objectMapper.getTypeFactory().constructCollectionType(List.class, GenerateDTO.RoundPlanItem.class)
                    );
                    gen.setRoundPlan(plan);
                } catch (Exception e) {
                    gen.setRoundPlan(null);
                }
            }
            boolean sequentialFlow = Integer.valueOf(1).equals(interview.getAnswerFlowVersion());
            QuestionsVO questions = sequentialFlow
                    ? aiService.generateSequentialQuestions(interview.getUserId(), gen)
                    : aiService.generateQuestions(interview.getUserId(), gen);

            // ③.5 工单G（#58）：删题前级联清理复习锚——题表物理删除后旧 id 永久失踪，顺序不可反
            reviewService.purgeItemsForInterview(interviewId);

            // ④ 先删后插（H5：半程遗骸先清，结果恒为 N 题不翻倍——T4 断言靠它）
            questionMapper.delete(new LambdaQueryWrapper<InterviewQuestion>()
                    .eq(InterviewQuestion::getInterviewId, interviewId));
            if (sequentialFlow && interview.getResumeId() == null) {
                InterviewQuestion opening = new InterviewQuestion();
                opening.setInterviewId(interviewId);
                opening.setCategory("HR");
                opening.setDifficulty(1);
                opening.setQuestionContent("你目前还没有提供简历，请先简单介绍一下你的教育背景、最熟悉的技术栈，以及你为「"
                        + interview.getTargetRole() + "」岗位做过哪些准备。");
                opening.setOrderNo(1);
                questionMapper.insert(opening);
            }
            int nextLegacyOrder = 1;
            for (QuestionItemVO item : questions.getQuestions()) {
                InterviewQuestion q = new InterviewQuestion();
                q.setInterviewId(interviewId);
                q.setCategory(item.getCategory());
                q.setDifficulty(item.getDifficulty());
                q.setQuestionContent(item.getQuestion());   // VO 短名映射表的长名
                q.setOrderNo(sequentialFlow ? item.getRoundNo() : nextLegacyOrder++);
                questionMapper.insert(q);
            }

            // ⑤ 完成边 4→1（题目就绪，用户可作答——R1 给 1 号状态的正身）
            interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                    .eq(Interview::getId, interviewId)
                    .eq(Interview::getStatus, 4)
                    .set(Interview::getStatus, 1));

            // ⑥ 全程才 ACK：活真正干完，账本销案（H2）
            redisTemplate.opsForStream().acknowledge(
                    InterviewStream.STREAM_KEY, InterviewStream.GROUP, msg.getId());
            log.info("出题完成 interviewId={} 题数={} delivery={}", interviewId,
                    sequentialFlow ? interview.getQuestionCount() : nextLegacyOrder - 1, deliveries);

        } catch (Exception e) {
            // 失败：不 ACK、不回滚状态——留在 4 等自恢复/claim 再投（delivery+1，三次到阈值见⓪）
            log.error("出题失败，消息留PEL待重投 interviewId={}", interviewId, e);
        }
    }

    /** 工单④清扫（H4 + R8 v1.2 修正：min-idle 300→600s，L3 双发×10题×5000尾部≈240s+排队抖动，300s 安全垫仅 60s）：
     *  每 5 分钟把闲置≥600s 的挂账夺回重投，等价 XAUTOCLAIM；夺回消息 delivery+1 进 process 由阈值闸裁决 */
    @Scheduled(fixedDelay = 300_000)
    public void sweep() {
        PendingMessages all = redisTemplate.opsForStream()
                .pending(InterviewStream.STREAM_KEY, InterviewStream.GROUP, Range.unbounded(), 100);
        if (all.isEmpty()) {
            return;
        }
        RecordId[] ids = new RecordId[all.size()];
        for (int i = 0; i < all.size(); i++) {
            ids[i] = all.get(i).getId();
        }
        List<MapRecord<String, Object, Object>> claimed = redisTemplate.opsForStream()
                .claim(InterviewStream.STREAM_KEY, InterviewStream.GROUP,
                        InterviewStream.CONSUMER, java.time.Duration.ofSeconds(600), ids);
        if (!claimed.isEmpty()) {
            log.info("清扫夺回 {} 条僵尸消息", claimed.size());
            claimed.forEach(this::process);
        }
    }
}
