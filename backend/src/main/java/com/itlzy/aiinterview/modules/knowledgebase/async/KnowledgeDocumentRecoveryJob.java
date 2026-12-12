package com.itlzy.aiinterview.modules.knowledgebase.async;

import com.itlzy.aiinterview.modules.knowledgebase.service.KnowledgeDocumentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeDocumentRecoveryJob {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeDocumentRecoveryJob.class);

    private final KnowledgeDocumentService documentService;

    public KnowledgeDocumentRecoveryJob(KnowledgeDocumentService documentService) {
        this.documentService = documentService;
    }

    @Scheduled(fixedDelayString = "${kb.document.stream.orphan-scan-interval-ms:60000}")
    public void recoverUploadsAndOrphans() {
        try {
            documentService.recoverStaleUploads();
        } catch (Exception e) {
            log.error("知识库 UPLOADING 恢复异常", e);
        }
        try {
            documentService.requeueOrphans();
        } catch (Exception e) {
            log.error("知识库解析孤儿补投异常", e);
        }
    }

    @Scheduled(fixedDelayString = "${kb.document.cleanup.retry-interval-ms:60000}")
    public void retryCleanups() {
        try {
            documentService.retryPendingCleanups();
        } catch (Exception e) {
            log.error("知识库清理重试异常", e);
        }
    }
}
