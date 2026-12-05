package com.itlzy.aiinterview.modules.interview.controller;

import com.itlzy.aiinterview.common.PageVO;
import com.itlzy.aiinterview.common.Result;
import com.itlzy.aiinterview.modules.interview.dto.AnswerDTO;
import com.itlzy.aiinterview.modules.interview.dto.CreateInterviewDTO;
import com.itlzy.aiinterview.modules.interview.service.InterviewService;
import com.itlzy.aiinterview.modules.interview.vo.*;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 面试场次模块（合同06 §2 三端点 + 合同07 J1 作答评分端点 + 06/07 增补：分页/取消/报告追问树）。
 *  @author 林子阳 */
@RestController
@RequestMapping("/interview")
public class InterviewController {

    private final InterviewService interviewService;

    public InterviewController(InterviewService interviewService) {
        this.interviewService = interviewService;
    }

    /** 创建面试：POST /interview——秒回 interviewId，生成在后台流里跑（06 §2） */
    @PostMapping
    public Result<InterviewCreateVO> create(@RequestAttribute("userId") Long userId,
                                            @Valid @RequestBody CreateInterviewDTO dto) {
        return Result.okData(interviewService.create(userId, dto));
    }

    /** 轮询面：GET /interview/{id}——status=1 才附题目（R1）；他人/不存在=404（T8） */
    @GetMapping("/{id}")
    public Result<InterviewDetailVO> detail(@RequestAttribute("userId") Long userId,
                                            @PathVariable Long id) {
        return Result.okData(interviewService.detail(userId, id));
    }

    /** 失败返工：POST /interview/{id}/retry（H5：3→0 返工边+重投同场；双击第二下 code=1 防抖） */
    @PostMapping("/{id}/retry")
    public Result<Void> retry(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        interviewService.retry(userId, id);
        return Result.ok("ok");
    }

    /** 作答并同步评分：PUT /interview/{id}/answer/{qid}（合同07 J1，单发~10s；评分失败不阻断提交——降级边见 Service） */
    @PutMapping("/{id}/answer/{qid}")
    public Result<AnswerScoreVO> answer(@RequestAttribute("userId") Long userId,
                                        @PathVariable Long id, @PathVariable Long qid,
                                        @Valid @RequestBody AnswerDTO dto) {
        return Result.okData(interviewService.answer(userId, id, qid, dto));
    }

    /** 合同15：服务端决定追问或推进主问题；无请求体，不接受客户端策略。 */
    @PostMapping("/{id}/advance/{qid}")
    public Result<InterviewAdvanceVO> advance(@RequestAttribute("userId") Long userId,
                                               @PathVariable Long id, @PathVariable Long qid) {
        return Result.okData(interviewService.advance(userId, id, qid));
    }

    /** 交卷：POST /interview/{id}/finish（合同07 J3，1→2 边+报告异步启动，秒回） */
    @PostMapping("/{id}/finish")
    public Result<Void> finish(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        interviewService.finish(userId, id);
        return Result.ok("已交卷，报告生成中");
    }

    /** 查报告：GET /interview/{id}/report（合同07 §2，按 report_status 分级响应；未交卷 P6 → code=1，归属沿 06 三态 404） */
    @GetMapping("/{id}/report")
    public Result<ReportVO> getReport(@RequestAttribute("userId") Long userId,
                                      @PathVariable Long id) {
        return Result.okData(interviewService.getReport(userId, id));
    }

    /** 手动重生报告：POST /interview/{id}/report/rebuild（S4：防抖与 retry 同构，秒回） */
    @PostMapping("/{id}/report/rebuild")
    public Result<Void> rebuildReport(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        interviewService.rebuildReport(userId, id);
        return Result.ok("报告重新生成中");
    }

    /** 记录分页：GET /interview/page（增补一；拦截器保护，userId=工牌不信参数；statusFilter 缺省=全部，越界文案沿用 03 §2.1 🔶a） */
    @GetMapping("/page")
    public Result<PageVO<InterviewListItemVO>> page(@RequestAttribute("userId") Long userId,
                                                    @RequestParam(defaultValue = "1") long page,
                                                    @RequestParam(defaultValue = "10") long size,
                                                    @RequestParam(required = false) Integer statusFilter) {
        return Result.okData(interviewService.page(userId, page, size, statusFilter));
    }

    /** 取消未就绪场次：POST /interview/{id}/cancel（增补二 #48：合法入边 {0,4}→5，重复取消幂等 code=0（🔶g=A）；他人/不存在统一 404） */
    @PostMapping("/{id}/cancel")
    public Result<Void> cancel(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        interviewService.cancel(userId, id);
        return Result.ok("ok");
    }
}
