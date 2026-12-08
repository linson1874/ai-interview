package com.itlzy.aiinterview.modules.interview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.itlzy.aiinterview.modules.ai.service.AiService;
import com.itlzy.aiinterview.modules.ai.vo.ReportDimensionVO;
import com.itlzy.aiinterview.modules.ai.vo.ReportImprovementVO;
import com.itlzy.aiinterview.modules.ai.vo.ReportSchema;
import com.itlzy.aiinterview.modules.ai.vo.ReportStrengthVO;
import com.itlzy.aiinterview.modules.interview.async.InterviewReportConsumer;
import com.itlzy.aiinterview.modules.interview.async.InterviewStream;
import com.itlzy.aiinterview.modules.interview.async.InterviewGenConsumer;
import com.itlzy.aiinterview.modules.interview.entity.Interview;
import com.itlzy.aiinterview.modules.interview.entity.InterviewQuestion;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewMapper;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewQuestionMapper;
import com.itlzy.aiinterview.modules.interview.service.impl.InterviewServiceImpl;
import com.itlzy.aiinterview.modules.interview.vo.ReportVO;
import com.itlzy.aiinterview.modules.knowledgebase.dao.KnowledgeSearchDao;
import com.itlzy.aiinterview.modules.review.scheduler.ReviewScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 合同13运行态验收：真实 MySQL/PG/Redis Stream 与消费者组装；AI 出站调用由 mock 隔离。
 */
@SpringBootTest(properties = "spring.data.redis.database=15")
@ActiveProfiles({"test", "dev"})
class Contract13RuntimeTest {

    /** 1024 维合成向量：匹配题池表定义，不调用外部 embedding 服务。 */
    private static final String TEST_VECTOR = "[" + "0.1,".repeat(1023) + "0.1]";

    @Autowired
    private InterviewMapper interviewMapper;
    @Autowired
    private InterviewQuestionMapper questionMapper;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private KnowledgeSearchDao knowledgeSearchDao;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    @Qualifier("mysqlDataSource")
    private DataSource mysqlDataSource;
    @Autowired
    @Qualifier("pgJdbcTemplate")
    private JdbcTemplate pgJdbcTemplate;

    /** 避免 Spring 定时任务竞争测试消息；手动创建真实消费者并驱动 poll()。 */
    @MockitoBean
    private InterviewReportConsumer scheduledReportConsumer;
    @MockitoBean
    private InterviewGenConsumer scheduledGenerationConsumer;
    @MockitoBean
    private ReviewScheduler scheduledReviewScheduler;
    @MockitoBean
    private InterviewServiceImpl scheduledOutboxService;
    @MockitoBean
    private AiService aiService;

    private JdbcTemplate mysqlJdbcTemplate;
    private InterviewReportConsumer reportConsumer;
    private final List<Long> createdInterviewIds = new ArrayList<>();
    private final List<Long> createdKbQuestionIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        mysqlJdbcTemplate = new JdbcTemplate(mysqlDataSource);
        reportConsumer = new InterviewReportConsumer(
                redisTemplate, interviewMapper, questionMapper, aiService, objectMapper, knowledgeSearchDao);
        redisTemplate.delete(InterviewStream.REPORT_STREAM_KEY);
        when(aiService.embed(anyString())).thenReturn(TEST_VECTOR);
    }

    @AfterEach
    void cleanUp() {
        for (Long interviewId : createdInterviewIds) {
            mysqlJdbcTemplate.update("DELETE FROM t_interview_question WHERE interview_id = ?", interviewId);
            mysqlJdbcTemplate.update("DELETE FROM t_interview WHERE id = ?", interviewId);
        }
        for (Long questionId : createdKbQuestionIds) {
            pgJdbcTemplate.update("DELETE FROM kb_question WHERE id = ?", questionId);
        }
        redisTemplate.delete(InterviewStream.REPORT_STREAM_KEY);
        createdInterviewIds.clear();
        createdKbQuestionIds.clear();
    }

    @Test
    void 消费者重建完整快照并使用真实PG组装标签() throws Exception {
        Long exactKbId = insertApprovedQuestion(
                "合同13精确标签题", "八股",
                "{Java,Spring,Java,ThisTagNameIsMoreThanThirtyTwoCharactersLong}", TEST_VECTOR);
        Long fallbackKbId = insertApprovedQuestion("合同13向量标签题", "项目", "{Redis}", TEST_VECTOR);

        stubReportSchema();
        Long interviewId = createInterview(1, "{\"legacyOnly\":true}", List.of(
                question("八股", 1, "IoC 如何工作？", "控制反转由容器管理对象创建。", 4, exactKbId),
                question("项目", 2, "描述项目中的缓存设计。", "我用 Redis 缓存热点数据。", 3, null),
                question("场景", 3, "如何排查线上延迟？", "先看指标，再定位调用链。", 5, 999_999_999L)));

        processInterviewMessage(interviewId);

        Interview stored = interviewMapper.selectById(interviewId);
        assertNotNull(stored);
        assertEquals(2, stored.getReportStatus(), "消费者应完成 report_status 1→2");
        assertNotNull(stored.getReportJson());
        assertFalse(stored.getReportJson().contains("legacyOnly"), "重建快照不能混入旧 JSON");

        JsonNode snapshot = objectMapper.readTree(stored.getReportJson());
        ReportVO report = objectMapper.treeToValue(snapshot, ReportVO.class);
        assertEquals("项目回答有实践依据，技术原理仍需补全", report.getHeadline());
        assertEquals("后端工程师", report.getSessionMeta().getTargetJob());
        assertNotNull(report.getSessionMeta().getCreateTime(), "场次创建时间应来自 MySQL 场次行");
        assertNull(report.getSessionMeta().getResumeId(), "无简历场次应保留 null");
        assertEquals(3, report.getScoredCount());
        assertEquals(3, report.getTotalCount());
        assertEquals(3, report.getDimensions().size());
        assertEquals(3, report.getDetails().size());
        assertEquals(List.of("Java", "Spring"), report.getDetails().get(0).getTags(),
                "精确 kbQuestionId 应从真实 PG 题库读取并去重");
        assertEquals(List.of("Redis"), report.getDetails().get(1).getTags(),
                "无 kbQuestionId 时应从真实 PG 向量检索并按 category 选标签");
        assertEquals(List.of(), report.getDetails().get(2).getTags(),
                "题库精确读取无结果时标签应为空数组");

        verify(aiService, times(1)).generateReport(anyList());
        verify(aiService, times(1)).embed("描述项目中的缓存设计。");
        assertNotEquals(exactKbId, fallbackKbId, "PG 夹具应成功插入两条不同题目");
    }

    @Test
    void 两道已评分题保留标题但不返回维度() throws Exception {
        stubReportSchema();
        Long interviewId = createInterview(0, null, List.of(
                question("八股", 1, "什么是依赖注入？", "由容器注入对象依赖。", 4, 999_999_981L),
                question("项目", 2, "如何设计缓存？", "按业务选择缓存策略。", 3, 999_999_982L)));

        processInterviewMessage(interviewId);

        ReportVO report = objectMapper.readValue(
                interviewMapper.selectById(interviewId).getReportJson(), ReportVO.class);
        assertEquals("项目回答有实践依据，技术原理仍需补全", report.getHeadline(),
                "有已评分回答时 headline 仍应由报告模型提供");
        assertEquals(2, report.getScoredCount());
        assertNull(report.getDimensions(), "少于3道已评分主问题时必须关闭维度样本");
        verify(aiService, times(1)).generateReport(anyList());
        verify(aiService, never()).embed(anyString());
    }

    @Test
    void 无有效答案时消费者写空字段且不调用报告模型() throws Exception {
        stubReportSchema();
        Long interviewId = createInterview(0, null, List.of(
                question("八股", 1, "什么是事务？", null, null, 999_999_991L),
                question("项目", 2, "介绍一个项目。", "   ", null, 999_999_992L)));

        processInterviewMessage(interviewId);

        Interview stored = interviewMapper.selectById(interviewId);
        assertNotNull(stored);
        assertEquals(2, stored.getReportStatus());
        ReportVO report = objectMapper.readValue(stored.getReportJson(), ReportVO.class);
        assertEquals("本场未提交有效作答，暂无整体评价。", report.getSummary());
        assertNull(report.getHeadline());
        assertNull(report.getDimensions());
        assertTrue(report.getStrengths().isEmpty());
        assertTrue(report.getImprovements().isEmpty());
        assertEquals(0, report.getScoredCount());
        assertEquals(2, report.getTotalCount());

        verify(aiService, never()).generateReport(anyList());
        verify(aiService, never()).embed(anyString());
    }

    private void stubReportSchema() {
        ReportSchema schema = new ReportSchema();
        schema.setSummary("回答展现了基础原理和项目实践。");
        schema.setHeadline("项目回答有实践依据，技术原理仍需补全");
        schema.setWeakPoints(List.of());

        ReportDimensionVO technical = new ReportDimensionVO();
        technical.setId("technicalAccuracy");
        technical.setName("技术准确度");
        technical.setScore(72);
        technical.setNote("主要结论正确。");
        ReportDimensionVO logic = new ReportDimensionVO();
        logic.setId("logicStructure");
        logic.setName("逻辑结构");
        logic.setScore(68);
        logic.setNote("回答顺序清楚。");
        ReportDimensionVO fluency = new ReportDimensionVO();
        fluency.setId("fluency");
        fluency.setName("表达清晰度");
        fluency.setScore(75);
        fluency.setNote("文字表达连贯。");
        schema.setDimensions(List.of(technical, logic, fluency));

        ReportStrengthVO strength = new ReportStrengthVO();
        strength.setId("clear-basics");
        strength.setTitle("基础结论明确");
        strength.setSummary("能说明核心概念。");
        schema.setStrengths(List.of(strength));

        ReportImprovementVO improvement = new ReportImprovementVO();
        improvement.setId("add-evidence");
        improvement.setPriority("medium");
        improvement.setTitle("补充验证依据");
        improvement.setEvidenceSummary("回答中的结果缺少验证过程。");
        improvement.setMissing("需要说明如何确认结果。");
        improvement.setExampleHeading("补充结果验证");
        improvement.setExampleAnswer("交代验证条件、观察结果和结论。");
        schema.setImprovements(List.of(improvement));
        when(aiService.generateReport(anyList())).thenReturn(schema);
    }

    private Long insertApprovedQuestion(String content, String category, String tags, String vector) {
        Long id = pgJdbcTemplate.queryForObject(
                "INSERT INTO kb_question (content, category, difficulty, tags, status, embedding) " +
                        "VALUES (?, ?, 2, ?::text[], 'approved', ?::vector) RETURNING id",
                Long.class, content, category, tags, vector);
        assertNotNull(id);
        createdKbQuestionIds.add(id);
        return id;
    }

    private Long createInterview(int reportStatus, String reportJson, List<QuestionFixture> fixtures) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        Long interviewId = transaction.execute(status -> {
            Interview interview = new Interview();
            interview.setUserId(1L);
            interview.setResumeId(null);
            interview.setTargetRole("后端工程师");
            interview.setStatus(2);
            interview.setReportStatus(reportStatus);
            interview.setReportJson(reportJson);
            interviewMapper.insert(interview);

            for (int i = 0; i < fixtures.size(); i++) {
                QuestionFixture fixture = fixtures.get(i);
                InterviewQuestion question = new InterviewQuestion();
                question.setInterviewId(interview.getId());
                question.setCategory(fixture.category());
                question.setDifficulty(fixture.difficulty());
                question.setQuestionContent(fixture.content());
                question.setUserAnswer(fixture.answer());
                question.setScore(fixture.score());
                question.setScoreComment(fixture.score() == null ? null : "回答基本正确。");
                question.setOrderNo(i + 1);
                question.setKbQuestionId(fixture.kbQuestionId());
                questionMapper.insert(question);
            }
            return interview.getId();
        });
        assertNotNull(interviewId);
        createdInterviewIds.add(interviewId);
        return interviewId;
    }

    private QuestionFixture question(
            String category, int difficulty, String content, String answer, Integer score, Long kbQuestionId) {
        return new QuestionFixture(category, difficulty, content, answer, score, kbQuestionId);
    }

    private void processInterviewMessage(Long interviewId) {
        MapRecord<String, Object, Object> message = StreamRecords
                .<String, Object, Object>newRecord()
                .in(InterviewStream.REPORT_STREAM_KEY)
                .ofMap(Map.of("interviewId", interviewId.toString()));
        RecordId recordId = redisTemplate.opsForStream().add(message);
        assertNotNull(recordId, "Redis 应返回真实 XADD 消息 ID");
        reportConsumer.ensureGroup();

        reportConsumer.poll();

        PendingMessages pending = redisTemplate.opsForStream().pending(
                InterviewStream.REPORT_STREAM_KEY,
                InterviewStream.REPORT_GROUP,
                org.springframework.data.domain.Range.just(recordId.getValue()),
                1);
        assertTrue(pending.isEmpty(), "消费者成功处理后应 XACK 清除 PEL 挂账");
    }

    private record QuestionFixture(
            String category, int difficulty, String content, String answer, Integer score, Long kbQuestionId) {
    }
}
