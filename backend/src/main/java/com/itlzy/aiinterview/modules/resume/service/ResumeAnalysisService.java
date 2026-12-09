package com.itlzy.aiinterview.modules.resume.service;

import com.itlzy.aiinterview.modules.resume.entity.ResumeAnalysis;

public interface ResumeAnalysisService {

    /** 创建或复用分析任务 */
    Long createOrReuseAnalysis(Long userId, Long resumeId) throws Exception;

    /** 获取任务详情 */
    ResumeAnalysis getAnalysis(Long userId, Long analysisId);

    /** 标记任务失败 */
    void markFailed(Long analysisId, String failureCode, String failureMessage);

    /** DB 已落库但 Stream 丢失的 QUEUED 任务补投。 */
    void requeueOrphans();

    /** 列出简历的所有分析任务（本人归属） */
    java.util.List<ResumeAnalysis> listByResume(Long userId, Long resumeId);
}
