package com.itlzy.aiinterview.modules.resume.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.itlzy.aiinterview.common.BusinessException;
import com.itlzy.aiinterview.common.ResultCode;
import com.itlzy.aiinterview.infrastructure.file.ResumeTextSanitizer;
import com.itlzy.aiinterview.modules.resume.entity.Resume;
import com.itlzy.aiinterview.modules.resume.entity.ResumeAnalysis;
import com.itlzy.aiinterview.modules.resume.mapper.ResumeAnalysisMapper;
import com.itlzy.aiinterview.modules.resume.mapper.ResumeMapper;
import com.itlzy.aiinterview.modules.resume.service.ResumeAnalysisService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Service
public class ResumeAnalysisServiceImpl implements ResumeAnalysisService {

    private static final String STREAM_KEY = "resume:analysis:stream";
    private static final String SOURCE_DOCUMENT = "DOCUMENT";
    private static final String STATUS_READY = "READY";

    private final ResumeAnalysisMapper analysisMapper;
    private final ResumeMapper resumeMapper;
    private final StringRedisTemplate redisTemplate;
    private final int orphanBatchSize;

    public ResumeAnalysisServiceImpl(ResumeAnalysisMapper analysisMapper,
                                     ResumeMapper resumeMapper,
                                     StringRedisTemplate redisTemplate,
                                     @Value("${resume.analysis.orphan-batch-size:20}") int orphanBatchSize) {
        this.analysisMapper = analysisMapper;
        this.resumeMapper = resumeMapper;
        this.redisTemplate = redisTemplate;
        this.orphanBatchSize = orphanBatchSize;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createOrReuseAnalysis(Long userId, Long resumeId) throws Exception {
        Resume resume = resumeMapper.selectOne(
                new LambdaQueryWrapper<Resume>()
                        .eq(Resume::getId, resumeId)
                        .eq(Resume::getUserId, userId));
        if (resume == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        if (!SOURCE_DOCUMENT.equals(resume.getSourceType()) || !STATUS_READY.equals(resume.getUploadStatus())) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "请上传 PDF 后分析");
        }
        if (resume.getFileSha256() == null || resume.getExtractedText() == null || resume.getExtractedText().isBlank()) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "简历文本尚未就绪，请重新上传");
        }

        String cleanedText = ResumeTextSanitizer.sanitize(resume.getExtractedText());
        if (!cleanedText.equals(resume.getExtractedText())) {
            int sanitized = resumeMapper.update(null, new LambdaUpdateWrapper<Resume>()
                    .eq(Resume::getId, resumeId)
                    .eq(Resume::getUserId, userId)
                    .eq(Resume::getUploadStatus, STATUS_READY)
                    .set(Resume::getExtractedText, cleanedText));
            if (sanitized != 1) {
                throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
            }
            // t_resume 是存量表，update_time 由 MySQL ON UPDATE 维护。
            resume.setExtractedText(cleanedText);
        }

        String inputHash = sha256Hex(resume.getFileSha256() + "\n" + cleanedText);

        List<ResumeAnalysis> active = analysisMapper.selectList(
                new LambdaQueryWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getUserId, userId)
                        .eq(ResumeAnalysis::getResumeId, resumeId)
                        .eq(ResumeAnalysis::getFileSha256, resume.getFileSha256())
                        .in(ResumeAnalysis::getStatus, List.of("QUEUED", "ANALYZING"))
                        .orderByDesc(ResumeAnalysis::getId)
                        .last("FOR UPDATE"));
        for (ResumeAnalysis existing : active) {
            String existingSnapshot = existing.getExtractedTextSnapshot();
            String cleanedSnapshot = existingSnapshot == null
                    ? null
                    : ResumeTextSanitizer.sanitize(existingSnapshot);
            boolean snapshotChanged = existingSnapshot != null && !cleanedSnapshot.equals(existingSnapshot);
            boolean sameInput = inputHash.equals(existing.getInputHash())
                    || cleanedText.equals(cleanedSnapshot);
            if (snapshotChanged || (sameInput && !inputHash.equals(existing.getInputHash()))) {
                LambdaUpdateWrapper<ResumeAnalysis> update = new LambdaUpdateWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getId, existing.getId())
                        .in(ResumeAnalysis::getStatus, List.of("QUEUED", "ANALYZING"))
                        .set(ResumeAnalysis::getExtractedTextSnapshot, cleanedSnapshot)
                        .set(ResumeAnalysis::getUpdateTime, LocalDateTime.now());
                if (cleanedText.equals(cleanedSnapshot)) {
                    update.set(ResumeAnalysis::getInputHash, inputHash);
                }
                analysisMapper.update(null, update);
            }
            if (sameInput) {
                return existing.getId();
            }
        }

        ResumeAnalysis task = new ResumeAnalysis();
        task.setUserId(userId);
        task.setResumeId(resumeId);
        task.setInputHash(inputHash);
        task.setDocumentFormat(resume.getDocumentFormat());
        task.setFileSha256(resume.getFileSha256());
        task.setExtractedTextSnapshot(cleanedText);
        task.setStatus("QUEUED");
        task.setStage("QUEUED");
        task.setProgress(0);
        task.setDeliveryCount(0);
        task.setDeleted(0);
        analysisMapper.insert(task);

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    redisTemplate.opsForStream().add(STREAM_KEY, Map.of("analysisId", task.getId().toString()));
                } catch (Exception ignored) {
                }
            }
        });
        return task.getId();
    }

    @Override
    public ResumeAnalysis getAnalysis(Long userId, Long analysisId) {
        ResumeAnalysis task = analysisMapper.selectById(analysisId);
        if (task == null || (task.getDeleted() != null && task.getDeleted() == 1) || !userId.equals(task.getUserId())) {
            return null;
        }
        return task;
    }

    @Override
    public void markFailed(Long analysisId, String failureCode, String failureMessage) {
        ResumeAnalysis task = new ResumeAnalysis();
        task.setId(analysisId);
        task.setStatus("FAILED");
        task.setStage("FAILED");
        task.setFailureCode(failureCode);
        task.setFailureMessage(failureMessage == null ? null :
                failureMessage.substring(0, Math.min(500, failureMessage.length())));
        analysisMapper.updateById(task);
    }

    @Override
    public void requeueOrphans() {
        List<ResumeAnalysis> orphans = analysisMapper.selectList(
                new LambdaQueryWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getStatus, "QUEUED")
                        .lt(ResumeAnalysis::getCreateTime, LocalDateTime.now().minusSeconds(15))
                        .orderByAsc(ResumeAnalysis::getId)
                        .last("LIMIT " + Math.max(1, orphanBatchSize)));
        for (ResumeAnalysis task : orphans) {
            try {
                redisTemplate.opsForStream().add(STREAM_KEY, Map.of("analysisId", task.getId().toString()));
            } catch (Exception e) {
                // 下次扫描再投
            }
        }
    }

    @Override
    public java.util.List<ResumeAnalysis> listByResume(Long userId, Long resumeId) {
        return analysisMapper.selectList(
                new LambdaQueryWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getUserId, userId)
                        .eq(ResumeAnalysis::getResumeId, resumeId)
                        .eq(ResumeAnalysis::getDeleted, 0)
                        .orderByDesc(ResumeAnalysis::getCreateTime));
    }

    private static String sha256Hex(String raw) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
    }
}
