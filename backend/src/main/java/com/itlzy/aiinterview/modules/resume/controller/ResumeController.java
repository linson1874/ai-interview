package com.itlzy.aiinterview.modules.resume.controller;

import com.itlzy.aiinterview.common.Result;
import com.itlzy.aiinterview.modules.resume.dto.ResumeSaveDTO;
import com.itlzy.aiinterview.modules.resume.service.ResumeService;
import com.itlzy.aiinterview.common.PageVO;
import com.itlzy.aiinterview.modules.resume.vo.ResumeDetailVO;
import com.itlzy.aiinterview.modules.resume.vo.ResumeListItemVO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 简历端点（合同03：五个 REST 端点，全部在登录拦截区内，无免检）。
 *  @author 林子阳 */
@RestController
@RequestMapping("/resume")
public class ResumeController {

    private final ResumeService resumeService;

    public ResumeController(ResumeService resumeService) {
        this.resumeService = resumeService;
    }

    /** 新建简历：POST /resume——注意方法里没有任何一处接收 userId 参数，户主从凭证来 */
    @PostMapping
    public Result<Void> create(@RequestAttribute("userId") Long userId,
                               @Valid @RequestBody ResumeSaveDTO dto) {
        resumeService.create(userId, dto);
        return Result.ok("ok");
    }

    /** 修改简历 */
    @PutMapping("/{id}")
    public Result<Void> update(@RequestAttribute("userId") Long userId,
                               @PathVariable Long id,
                               @Valid @RequestBody ResumeSaveDTO dto) {
        resumeService.update(userId, id, dto);
        return Result.ok("ok");
    }

    /** 删除简历：DELETE /resume/{id}——幂等+防枚举：不论归属/存在/已删一律 code=0（D7，v1.2 裁决废弃旧双查鉴别版） */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@RequestAttribute("userId") Long userId,
                               @PathVariable Long id) {
        resumeService.delete(userId, id);
        return Result.ok("ok");
    }

    /** 分页：GET /resume/page?page=1&size=10——defaultValue 兜住"不传"，越界校验在 Service（03 §2.1） */
    @GetMapping("/page")
    public Result<PageVO<ResumeListItemVO>> page(@RequestAttribute("userId") Long userId,
                                                 @RequestParam(defaultValue = "1") long page,
                                                 @RequestParam(defaultValue = "10") long size) {
        return Result.okData(resumeService.page(userId, page, size));
    }

    /** 简历详情 */
    @GetMapping("/{id}")
    public Result<ResumeDetailVO> detail(@RequestAttribute("userId") Long userId,
                                         @PathVariable Long id) {
        return Result.okData(resumeService.detail(userId, id));
    }
}