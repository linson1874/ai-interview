package com.itlzy.aiinterview.modules.interview;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.itlzy.aiinterview.modules.interview.async.InterviewStream;
import com.itlzy.aiinterview.modules.interview.entity.Interview;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewMapper;
import com.itlzy.aiinterview.modules.ai.service.AiService;
import com.itlzy.aiinterview.modules.interview.service.impl.InterviewServiceImpl;
import com.itlzy.aiinterview.modules.interview.async.InterviewGenConsumer;
import com.itlzy.aiinterview.modules.interview.async.InterviewReportConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StringRedisTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** C2 集成实证（#86R 补测，合同06/07 增补二）：排队中场次取消到 5 后，
 *  outbox 补投扫描不再命中——沉默即正证（R7 补投，免疫论证 §2.3）。
 *  消费者以 @MockBean 禁用（poll/sweep 变 no-op）：消除每秒抢单竞态，
 *  也保证测试自身零 AI 调用；AiService 同样 mock 双保险。 */
@SpringBootTest
class InterviewCancelOutboxTest {

    /** 测试专用 userId：与真实数据物理隔离，前后物理删除 */
    private static final long TEST_USER = 990001L;

    @Autowired
    private InterviewServiceImpl interviewService;   // 注入实现类：outboxResend 是 @Scheduled 方法，不在接口上
    @Autowired
    private InterviewMapper interviewMapper;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private DataSource dataSource;
    @MockBean
    private AiService aiService;
    @MockBean
    private InterviewGenConsumer genConsumer;
    @MockBean
    private InterviewReportConsumer reportConsumer;

    @BeforeEach
    @AfterEach
    void cleanUp() throws Exception {
        // 物理删除（MP 的 deleteById 走逻辑删除，会让 selectById 查不到但行还在，故走原生 SQL）
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.executeUpdate("DELETE FROM t_interview WHERE user_id = " + TEST_USER);
        }
    }

    /** 出题流里属于本场次的消息数（归因到 interviewId，隔离其他行的补投噪音） */
    private long countMyMessages(long interviewId) {
        List<MapRecord<String, Object, Object>> all =
                redisTemplate.opsForStream().range(InterviewStream.STREAM_KEY, Range.unbounded());
        if (all == null) {
            return 0;
        }
        String mine = String.valueOf(interviewId);
        return all.stream()
                .filter(m -> mine.equals(String.valueOf(m.getValue().get("interviewId"))))
                .count();
    }

    @Test
    void C2_排队中取消后outbox不再捞该场次() {
        // 造一条 status=0 的排队场次
        Interview iv = new Interview();
        iv.setUserId(TEST_USER);
        iv.setStatus(0);
        iv.setQuestionCount(5);
        interviewMapper.insert(iv);

        // 造 stale：update_time 显式拨回 61 秒前（存量表 DB 钟自维护，测试仅为触发扫描条件）
        interviewMapper.update(null, new LambdaUpdateWrapper<Interview>()
                .eq(Interview::getId, iv.getId())
                .set(Interview::getUpdateTime, LocalDateTime.now().minusSeconds(61)));

        // 正证：outbox 扫描会捞 status=0 且 stale 的行 → 重投一条本场次消息
        long before = countMyMessages(iv.getId());
        interviewService.outboxResend();
        long afterFirstScan = countMyMessages(iv.getId());
        assertEquals(before + 1, afterFirstScan, "outbox 应捞到 stale 排队行并重投一条本场次消息");

        // 取消：0→5（取消时刻=update_time 由 DB 钟刷新，两代制）
        interviewService.cancel(TEST_USER, iv.getId());
        assertEquals(5, interviewMapper.selectById(iv.getId()).getStatus(), "取消后状态应为 5");

        // 沉默即正证：cancel 后再扫一轮，本场次消息数零增长（扫描条件 status=0 对 5 恒不命中）
        interviewService.outboxResend();
        assertEquals(afterFirstScan, countMyMessages(iv.getId()), "已取消场次不应再被 outbox 补投");
    }
}
