package com.itlzy.aiinterview.modules.interview.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.itlzy.aiinterview.common.BusinessException;
import com.itlzy.aiinterview.common.ResultCode;
import com.itlzy.aiinterview.modules.interview.entity.Interview;
import com.itlzy.aiinterview.modules.interview.entity.InterviewQuestion;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewMapper;
import com.itlzy.aiinterview.modules.interview.mapper.InterviewQuestionMapper;
import com.itlzy.aiinterview.modules.interview.service.FollowupService;
import com.itlzy.aiinterview.modules.interview.service.impl.InterviewWriteService;
import com.itlzy.aiinterview.modules.ai.service.AiService;
import com.itlzy.aiinterview.modules.resume.service.ResumeService;
import com.itlzy.aiinterview.modules.review.service.ReviewService;
import com.itlzy.aiinterview.modules.interview.vo.ReportFollowupVO;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 面试记录分页参数校验与报告追问树组装的纯逻辑对拍（零库零 token，FollowupDecisionTest 同款风格）：
 *  增补一 L2/L3/statusFilter 校验（🔶a/c）+ 增补三 RF1/RF2 追问树组装（🔶i/j）+ cancel 分发 C1/C4/C5/C6 纯逻辑面；
 *  涉库场景（L1/L4-L6、C2 全链、C3/C5-C7 全链、RF3 快照复测）走 Apifox 接口验收，C2 沉默正证见 InterviewCancelOutboxTest。 */
class InterviewAmendmentLogicTest {

    // ---------- 分页参数校验 ----------

    @Test
    void L2_页大小越界_沿用03文案() {
        for (long size : new long[]{0, 51, 99999}) {
            BusinessException e = assertThrows(BusinessException.class,
                    () -> InterviewServiceImpl.validatePageParams(1, size, null), "size=" + size);
            assertEquals(ResultCode.PARAM_INVALID, e.getResultCode());
            assertEquals(2, e.getResultCode().getCode());
            assertEquals("每页条数需在1-50之间", e.getMessage());
        }
    }

    @Test
    void L3_页码小于1_沿用03文案() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> InterviewServiceImpl.validatePageParams(0, 10, null));
        assertEquals(ResultCode.PARAM_INVALID, e.getResultCode());
        assertEquals("页码不能小于1", e.getMessage());
    }

    @Test
    void statusFilter_非法值弹回_含内部中间态4() {
        for (Integer filter : new Integer[]{0, 4, 6, 99}) {
            BusinessException e = assertThrows(BusinessException.class,
                    () -> InterviewServiceImpl.validatePageParams(1, 10, filter), "filter=" + filter);
            assertEquals("筛选状态不支持", e.getMessage());
        }
    }

    @Test
    void statusFilter_合法域与缺省全通过() {
        assertDoesNotThrow(() -> InterviewServiceImpl.validatePageParams(1, 10, null));
        for (Integer filter : new Integer[]{1, 2, 3, 5}) {
            assertDoesNotThrow(() -> InterviewServiceImpl.validatePageParams(1, 10, filter), "filter=" + filter);
        }
    }

    // ---------- 追问树组装 ----------

    private InterviewQuestion row(long id, Long parentId, String strategy, Integer score,
                                  String comment, String userAnswer) {
        InterviewQuestion q = new InterviewQuestion();
        q.setId(id);
        q.setParentQuestionId(parentId);
        q.setQuestionContent("题面" + id);
        q.setStrategy(strategy);
        q.setScore(score);
        q.setScoreComment(comment);
        q.setUserAnswer(userAnswer);
        return q;
    }

    @Test
    void RF1_两层追问树_depth与字段逐格对拍() {
        // 主题行 id=10 → 追问 11(depth=1, 下钻) → 追问 12(depth=2, 换角度)；uk_parent 一父一子
        List<InterviewQuestion> rows = List.of(
                row(11L, 10L, "下钻", 4, "有深度", "我的回答11"),
                row(12L, 11L, "换角度", 3, "还行", "我的回答12"));
        Map<Long, List<InterviewQuestion>> byParent = rows.stream()
                .collect(Collectors.groupingBy(InterviewQuestion::getParentQuestionId));

        List<ReportFollowupVO> tree = InterviewServiceImpl.buildFollowupChildren(10L, byParent, 1);
        assertEquals(1, tree.size(), "uk_parent：一层至多一子");

        ReportFollowupVO depth1 = tree.get(0);
        assertEquals(11L, depth1.getId());
        assertEquals(1, depth1.getDepth());
        assertEquals("下钻", depth1.getStrategy(), "策略中文字面直出");
        assertEquals(4, depth1.getScore());
        assertEquals("有深度", depth1.getScoreComment());
        assertEquals("我的回答11", depth1.getUserAnswer(), "userAnswer 必留，与主题行对称");

        List<ReportFollowupVO> depth2List = depth1.getFollowups();
        assertEquals(1, depth2List.size());
        ReportFollowupVO depth2 = depth2List.get(0);
        assertEquals(12L, depth2.getId());
        assertEquals(2, depth2.getDepth(), "RF1：depth=1/2 沿父链派生");
        assertEquals("换角度", depth2.getStrategy());
        assertEquals(3, depth2.getScore());
        assertEquals("还行", depth2.getScoreComment());

        assertEquals(List.of(), depth2.getFollowups(), "叶子=空数组不是缺字段");
    }

    @Test
    void RF2_无追问_主题行挂空数组() {
        Map<Long, List<InterviewQuestion>> empty = Map.of();
        List<ReportFollowupVO> tree = InterviewServiceImpl.buildFollowupChildren(10L, empty, 1);
        assertTrue(tree.isEmpty(), "无追问=空数组，绝不缺字段/null");
    }

    // ---------- cancel 业务码分发（#86R 补测：C4/C5 纯逻辑面，mock 依赖直调 Service） ----------

    /** 全依赖 mock 的 Service 实例：只为了直调 cancel 的分发逻辑，不碰任何外部资源 */
    private InterviewServiceImpl serviceWithMapper(InterviewMapper mapper) {
        return new InterviewServiceImpl(
                mapper,
                mock(InterviewQuestionMapper.class),
                mock(ResumeService.class),
                mock(AiService.class),
                mock(StringRedisTemplate.class),
                mock(ObjectMapper.class),
                mock(ReviewService.class),
                mock(InterviewWriteService.class),
                mock(FollowupService.class),
                mock(com.itlzy.aiinterview.modules.interview.config.FollowupProperties.class));
    }

    private Interview own(int status) {
        Interview iv = new Interview();
        iv.setId(20L);
        iv.setUserId(1L);
        iv.setStatus(status);
        return iv;
    }

    @Test
    void C5_已交卷取消_返回code1固定文案() {
        InterviewMapper mapper = mock(InterviewMapper.class);
        when(mapper.selectOne(any())).thenReturn(own(2));

        BusinessException e = assertThrows(BusinessException.class,
                () -> serviceWithMapper(mapper).cancel(1L, 20L));
        assertEquals(1, e.getResultCode().getCode());
        assertEquals("本场已交卷，无法取消", e.getMessage());
        verify(mapper, never()).update(any(), any());   // 未触碰状态机，拒绝发生在 CAS 之前
    }

    @Test
    void C4_已取消场次重复取消_幂等成功不再写库() {
        InterviewMapper mapper = mock(InterviewMapper.class);
        when(mapper.selectOne(any())).thenReturn(own(5));

        // 不抛异常即 code=0（🔶g=A：目标终态唯一，双击/网络重试与首调同结果，D7 删除接口先例照搬）
        serviceWithMapper(mapper).cancel(1L, 20L);
        verify(mapper, never()).update(any(), any());   // 幂等路径零写库
    }

    @Test
    void C6_失败场次取消_报状态不符() {
        InterviewMapper mapper = mock(InterviewMapper.class);
        when(mapper.selectOne(any())).thenReturn(own(3));

        BusinessException e = assertThrows(BusinessException.class,
                () -> serviceWithMapper(mapper).cancel(1L, 20L));
        assertEquals(1, e.getResultCode().getCode());
        assertEquals("生成失败场次不可取消", e.getMessage());   // 🔶e：retry 域={3}，cancel 不入域
    }

    @Test
    void C1归属_查无此人_统一404() {
        InterviewMapper mapper = mock(InterviewMapper.class);
        when(mapper.selectOne(any())).thenReturn(null);

        BusinessException e = assertThrows(BusinessException.class,
                () -> serviceWithMapper(mapper).cancel(1L, 20L));
        assertEquals(404, e.getResultCode().getCode());   // T8：他人/不存在不泄存在性
    }
}
