package com.itlzy.aiinterview.modules.resume.async;

import com.itlzy.aiinterview.modules.resume.service.ResumeAnalysisService;
import com.itlzy.aiinterview.modules.resume.service.ResumeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 合同12：UPLOADING 中断恢复、对象清理重试、分析任务孤儿补投。 */
@Component
public class ResumeDocumentRecoveryJob {

    private static final Logger log = LoggerFactory.getLogger(ResumeDocumentRecoveryJob.class);

    private final ResumeService resumeService;
    private final ResumeAnalysisService analysisService;

    public ResumeDocumentRecoveryJob(ResumeService resumeService, ResumeAnalysisService analysisService) {
        this.resumeService = resumeService;
        this.analysisService = analysisService;
    }

    @Scheduled(fixedDelayString = "${resume.analysis.orphan-scan-interval-ms:60000}")
    public void recoverUploadsAndOrphans() {
        try {
            resumeService.recoverStaleUploads();
        } catch (Exception e) {
            log.error("恢复UPLOADING异常", e);
        }
        try {
            analysisService.requeueOrphans();
        } catch (Exception e) {
            log.error("分析孤儿补投异常", e);
        }
    }

    @Scheduled(fixedDelayString = "${resume.analysis.cleanup-retry-interval-ms:60000}")
    public void retryCleanups() {
        try {
            resumeService.retryPendingCleanups();
        } catch (Exception e) {
            log.error("对象清理重试异常", e);
        }
        try {
            resumeService.retryAllPendingCleanups();
        } catch (Exception e) {
            log.error("全量清理重试异常", e);
        }
    }
}
