package com.itlzy.aiinterview.modules.knowledgebase.controller;

import com.itlzy.aiinterview.common.PageVO;
import com.itlzy.aiinterview.common.Result;
import com.itlzy.aiinterview.modules.knowledgebase.service.KnowledgeDocumentService;
import com.itlzy.aiinterview.modules.knowledgebase.vo.KnowledgeDocumentVO;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/knowledge-base/documents")
public class KnowledgeDocumentController {

    private final KnowledgeDocumentService documentService;

    public KnowledgeDocumentController(KnowledgeDocumentService documentService) {
        this.documentService = documentService;
    }

    @PostMapping
    public Result<KnowledgeDocumentVO> upload(@RequestAttribute("userId") Long userId,
                                              @RequestParam("file") MultipartFile file,
                                              @RequestParam(value = "category", required = false) String category) throws Exception {
        return Result.okData(documentService.upload(userId, file, category));
    }

    @GetMapping("/page")
    public Result<PageVO<KnowledgeDocumentVO>> page(@RequestAttribute("userId") Long userId,
                                                    @RequestParam(defaultValue = "1") long page,
                                                    @RequestParam(defaultValue = "10") long size,
                                                    @RequestParam(required = false) String keyword,
                                                    @RequestParam(required = false) String category,
                                                    @RequestParam(required = false) String status) {
        return Result.okData(documentService.page(userId, page, size, keyword, category, status));
    }

    @GetMapping("/{id}")
    public Result<KnowledgeDocumentVO> detail(@RequestAttribute("userId") Long userId,
                                              @PathVariable Long id) {
        return Result.okData(documentService.detail(userId, id));
    }

    @GetMapping("/{id}/file")
    public void download(@RequestAttribute("userId") Long userId,
                         @PathVariable Long id,
                         HttpServletResponse response) throws Exception {
        KnowledgeDocumentVO meta = documentService.fileMeta(userId, id);
        try (InputStream in = documentService.openFile(userId, id)) {
            String mime = switch (meta.getFormat()) {
                case "PDF" -> "application/pdf";
                case "DOCX" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
                case "MD" -> "text/markdown";
                default -> "text/plain";
            };
            String encoded = URLEncoder.encode(meta.getFileName(), StandardCharsets.UTF_8).replace("+", "%20");
            response.setContentType(mime);
            response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''" + encoded);
            response.setHeader("Cache-Control", "private, no-store");
            in.transferTo(response.getOutputStream());
        }
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@RequestAttribute("userId") Long userId,
                               @PathVariable Long id) {
        documentService.delete(userId, id);
        return Result.ok("ok");
    }

    @PostMapping("/{id}/retry")
    public Result<KnowledgeDocumentVO> retry(@RequestAttribute("userId") Long userId,
                                             @PathVariable Long id) {
        return Result.okData(documentService.retry(userId, id));
    }
}
