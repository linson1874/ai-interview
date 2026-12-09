package com.itlzy.aiinterview.modules.resume.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.itlzy.aiinterview.common.BusinessException;
import com.itlzy.aiinterview.common.Result;
import com.itlzy.aiinterview.common.ResultCode;
import com.itlzy.aiinterview.modules.ai.vo.ResumeAnalysisReportSchema;
import com.itlzy.aiinterview.modules.resume.dto.ResumeSaveDTO;
import com.itlzy.aiinterview.modules.resume.entity.ResumeAnalysis;
import com.itlzy.aiinterview.modules.resume.service.ResumeAnalysisService;
import com.itlzy.aiinterview.modules.resume.service.ResumeService;
import com.itlzy.aiinterview.common.PageVO;
import com.itlzy.aiinterview.modules.resume.vo.ResumeAnalysisVO;
import com.itlzy.aiinterview.modules.resume.vo.ResumeDetailVO;
import com.itlzy.aiinterview.modules.resume.vo.ResumeListItemVO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/** 简历端点（合同03：五个 REST 端点，全部在登录拦截区内，无免检）。
 *  @author 林子阳 */
@RestController
@RequestMapping("/resume")
public class ResumeController {

    private final ResumeService resumeService;
    private final ResumeAnalysisService analysisService;
    private final ObjectMapper objectMapper;

    public ResumeController(ResumeService resumeService,
                            ResumeAnalysisService analysisService,
                            ObjectMapper objectMapper) {
        this.resumeService = resumeService;
        this.analysisService = analysisService;
        this.objectMapper = objectMapper;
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

    /** 合同12：上传PDF简历 */
    @PostMapping("/upload")
    public Result<com.itlzy.aiinterview.modules.resume.service.ResumeUploadResult> upload(
            @RequestAttribute("userId") Long userId,
            @RequestParam("file") MultipartFile file) throws Exception {
        if (file.isEmpty()) {
            return Result.err(com.itlzy.aiinterview.common.ResultCode.PARAM_INVALID, "文件为空", "PDF_INVALID");
        }
        var result = resumeService.uploadDocument(userId, file.getInputStream(), file.getOriginalFilename(), file.getSize());
        return Result.okData(result);
    }

    /** 合同12：下载原PDF文件 */
    @GetMapping("/{id}/file")
    public void downloadFile(@RequestAttribute("userId") Long userId,
                             @PathVariable Long id,
                             jakarta.servlet.http.HttpServletResponse response) throws Exception {
        try (var in = resumeService.getDocumentFile(userId, id)) {
            response.setContentType("application/pdf");
            response.setHeader("Content-Disposition", "attachment; filename=\"resume.pdf\"");
            in.transferTo(response.getOutputStream());
        }
    }

    /** 合同12：获取简历的所有分析任务（用于复用已成功的结果） */
    @GetMapping("/{resumeId}/analyses")
    public Result<java.util.List<ResumeAnalysisVO>> listAnalyses(@RequestAttribute("userId") Long userId,
                                                                  @PathVariable Long resumeId) {
        java.util.List<ResumeAnalysis> list = analysisService.listByResume(userId, resumeId);
        java.util.List<ResumeAnalysisVO> vos = new java.util.ArrayList<>();
        for (ResumeAnalysis t : list) {
            ResumeAnalysisVO vo = new ResumeAnalysisVO();
            vo.setAnalysisId(t.getId());
            vo.setResumeId(t.getResumeId());
            vo.setStatus(t.getStatus());
            vo.setStage(t.getStage());
            vo.setProgress(t.getProgress());
            vo.setFailureCode(t.getFailureCode());
            vo.setFailureMessage(t.getFailureMessage());
            if ("SUCCEEDED".equals(t.getStatus()) && t.getReportJson() != null && !t.getReportJson().isBlank()) {
                try {
                    vo.setReport(objectMapper.readValue(t.getReportJson(), ResumeAnalysisReportSchema.class));
                } catch (Exception ignored) {}
            }
            vos.add(vo);
        }
        return Result.okData(vos);
    }

    /** 合同12：创建/复用分析任务 */
    @PostMapping("/{resumeId}/analyses")
    public Result<Map<String, Long>> createAnalysis(@RequestAttribute("userId") Long userId,
                                                    @PathVariable Long resumeId) throws Exception {
        Long analysisId = analysisService.createOrReuseAnalysis(userId, resumeId);
        return Result.okData(Map.of("analysisId", analysisId));
    }

    /** 合同12：查询分析任务；不存在/非本人/已删 → 404 */
    @GetMapping("/analyses/{analysisId}")
    public Result<ResumeAnalysisVO> getAnalysis(@RequestAttribute("userId") Long userId,
                                                @PathVariable Long analysisId) throws Exception {
        ResumeAnalysis task = analysisService.getAnalysis(userId, analysisId);
        if (task == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        ResumeAnalysisVO vo = new ResumeAnalysisVO();
        vo.setAnalysisId(task.getId());
        vo.setResumeId(task.getResumeId());
        vo.setStatus(task.getStatus());
        vo.setStage(task.getStage());
        vo.setProgress(task.getProgress());
        vo.setFailureCode(task.getFailureCode());
        vo.setFailureMessage(task.getFailureMessage());
        if ("SUCCEEDED".equals(task.getStatus()) && task.getReportJson() != null && !task.getReportJson().isBlank()) {
            vo.setReport(objectMapper.readValue(task.getReportJson(), ResumeAnalysisReportSchema.class));
        }
        return Result.okData(vo);
    }
}