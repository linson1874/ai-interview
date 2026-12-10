package com.itlzy.aiinterview.modules.resume.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.itlzy.aiinterview.common.BusinessException;
import com.itlzy.aiinterview.common.ResultCode;
import com.itlzy.aiinterview.infrastructure.file.ResumeDocumentException;
import com.itlzy.aiinterview.infrastructure.file.ResumeDocumentExtractor;
import com.itlzy.aiinterview.infrastructure.file.ResumeTextSanitizer;
import com.itlzy.aiinterview.infrastructure.storage.PrivateObjectStorage;
import com.itlzy.aiinterview.modules.resume.dto.ResumeSaveDTO;
import com.itlzy.aiinterview.modules.resume.entity.Resume;
import com.itlzy.aiinterview.modules.resume.entity.ResumeAnalysis;
import com.itlzy.aiinterview.modules.resume.mapper.ResumeAnalysisMapper;
import com.itlzy.aiinterview.modules.resume.mapper.ResumeMapper;
import com.itlzy.aiinterview.modules.resume.service.ResumeService;
import com.itlzy.aiinterview.modules.resume.service.ResumeUploadResult;
import com.itlzy.aiinterview.common.PageVO;
import com.itlzy.aiinterview.modules.resume.vo.ResumeDetailVO;
import com.itlzy.aiinterview.modules.resume.vo.ResumeListItemVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** 简历业务逻辑。
 *  @author 林子阳 */
@Slf4j
@Service
public class ResumeServiceImpl implements ResumeService {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String SOURCE_DOCUMENT = "DOCUMENT";
    private static final String SOURCE_LEGACY = "LEGACY";
    private static final String STATUS_READY = "READY";
    private static final String STATUS_UPLOADING = "UPLOADING";
    private static final String STATUS_FAILED = "FAILED";

    private final ResumeMapper resumeMapper;
    private final ResumeAnalysisMapper analysisMapper;
    private final ObjectMapper objectMapper;
    private final ResumeDocumentExtractor documentExtractor;
    private final PrivateObjectStorage objectStorage;
    private final long maxBytes;
    private final int staleUploadingMinutes;
    private final int cleanupBatchSize;

    public ResumeServiceImpl(ResumeMapper resumeMapper,
                             ResumeAnalysisMapper analysisMapper,
                             ObjectMapper objectMapper,
                             ResumeDocumentExtractor documentExtractor,
                             PrivateObjectStorage objectStorage,
                             @Value("${resume.document.max-bytes:10485760}") long maxBytes,
                             @Value("${resume.analysis.stale-uploading-minutes:10}") int staleUploadingMinutes,
                             @Value("${resume.analysis.cleanup-batch-size:20}") int cleanupBatchSize) {
        this.resumeMapper = resumeMapper;
        this.analysisMapper = analysisMapper;
        this.objectMapper = objectMapper;
        this.documentExtractor = documentExtractor;
        this.objectStorage = objectStorage;
        this.maxBytes = maxBytes;
        this.staleUploadingMinutes = staleUploadingMinutes;
        this.cleanupBatchSize = cleanupBatchSize;
    }

    /** 校验并清洗技能列表（合同§2.1）：skills 先 trim 后判，单条>20 字报错，返回清洗后的列表 */
    private List<String> cleanAndValidateSkills(List<String> skills) {
        List<String> cleaned = new ArrayList<>();
        for (String s : skills) {
            if (s == null) continue;
            String trimmed = s.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.length() > 20) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "单个技能名称不能超过20个字");
            }
            cleaned.add(trimmed);
        }
        if (cleaned.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "请至少填写一项技能");
        }
        return cleaned;
    }

    private String skillsToJson(List<String> skills) {
        try {
            return objectMapper.writeValueAsString(skills);
        } catch (JsonProcessingException e) {
            log.error("skills序列化异常", e);
            throw new BusinessException(ResultCode.SERVER_ERROR, "系统繁忙");
        }
    }

    private List<String> jsonToSkills(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, String.class));
        } catch (JsonProcessingException e) {
            log.error("skills反序列化异常, json={}", json, e);
            throw new BusinessException(ResultCode.SERVER_ERROR, "系统繁忙");
        }
    }

    private Resume getOwnResumeOr404(Long userId, Long id) {
        Resume resume = resumeMapper.selectOne(
                new LambdaQueryWrapper<Resume>()
                        .eq(Resume::getId, id)
                        .eq(Resume::getUserId, userId));
        if (resume == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        return resume;
    }

    @Override
    public void create(Long userId, ResumeSaveDTO dto) {
        Resume resume = new Resume();
        resume.setUserId(userId);
        resume.setRealName(dto.getRealName());
        resume.setTargetJob(dto.getTargetJob());
        resume.setEducation(dto.getEducation());
        resume.setSkills(skillsToJson(cleanAndValidateSkills(dto.getSkills())));
        resume.setSelfIntro(dto.getSelfIntro());
        resume.setSourceType(SOURCE_LEGACY);
        resume.setCleanupStatus("NONE");
        resumeMapper.insert(resume);
    }

    @Override
    public ResumeDetailVO detail(Long userId, Long id) {
        Resume resume = getOwnResumeOr404(userId, id);
        ResumeDetailVO vo = new ResumeDetailVO();
        vo.setId(resume.getId());
        vo.setRealName(resume.getRealName());
        vo.setTargetJob(resume.getTargetJob());
        vo.setEducation(resume.getEducation());
        vo.setSkills(jsonToSkills(resume.getSkills()));
        vo.setSelfIntro(resume.getSelfIntro());
        vo.setCreateTime(resume.getCreateTime());
        vo.setSourceType(resume.getSourceType());
        vo.setDocumentFormat(resume.getDocumentFormat());
        vo.setOriginalFilename(resume.getOriginalFilename());
        vo.setFileSize(resume.getFileSize());
        vo.setPageCount(resume.getPageCount());
        vo.setUploadStatus(resume.getUploadStatus());
        return vo;
    }

    @Override
    public void update(Long userId, Long id, ResumeSaveDTO dto) {
        Resume resume = getOwnResumeOr404(userId, id);
        if (SOURCE_DOCUMENT.equals(resume.getSourceType())) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "文档简历请重新上传，不支持表单编辑");
        }
        resume.setRealName(dto.getRealName());
        resume.setTargetJob(dto.getTargetJob());
        resume.setEducation(dto.getEducation());
        resume.setSkills(skillsToJson(cleanAndValidateSkills(dto.getSkills())));
        resume.setSelfIntro(dto.getSelfIntro());
        resumeMapper.updateById(resume);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long userId, Long id) {
        Resume resume = resumeMapper.selectOne(
                new LambdaQueryWrapper<Resume>()
                        .eq(Resume::getId, id)
                        .eq(Resume::getUserId, userId));
        if (resume == null) {
            return;
        }
        analysisMapper.delete(new LambdaQueryWrapper<ResumeAnalysis>()
                .eq(ResumeAnalysis::getResumeId, id)
                .eq(ResumeAnalysis::getUserId, userId));
        final boolean needCleanup = SOURCE_DOCUMENT.equals(resume.getSourceType()) && resume.getObjectKey() != null;
        final String objectKey = resume.getObjectKey();
        if (needCleanup) {
            resumeMapper.updateCleanupStatus(id, "PENDING");
        }
        resumeMapper.delete(
                new LambdaQueryWrapper<Resume>()
                        .eq(Resume::getId, id)
                        .eq(Resume::getUserId, userId));
        if (needCleanup) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        objectStorage.deleteObject(objectKey);
                        resumeMapper.updateCleanupStatus(id, "DONE");
                    } catch (Exception e) {
                        log.warn("简历对象清理失败 resumeId={} key={}", id, objectKey, e);
                    }
                }
            });
        }
    }

    @Override
    public PageVO<ResumeListItemVO> page(Long userId, long page, long size) {
        if (size < 1 || size > 50) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "每页条数需在1-50之间");
        }
        if (page < 1) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "页码不能小于1");
        }

        Page<Resume> mpPage = new Page<>(page, size);
        resumeMapper.selectPage(mpPage,
                new LambdaQueryWrapper<Resume>()
                        .eq(Resume::getUserId, userId)
                        .orderByDesc(Resume::getCreateTime)
                        .orderByDesc(Resume::getId));
        return PageVO.of(mpPage, this::toListItemVO);
    }

    private ResumeListItemVO toListItemVO(Resume resume) {
        ResumeListItemVO vo = new ResumeListItemVO();
        vo.setId(resume.getId());
        vo.setRealName(resume.getRealName());
        vo.setTargetJob(resume.getTargetJob());
        vo.setSkills(SOURCE_DOCUMENT.equals(resume.getSourceType()) ? List.of() : jsonToSkills(resume.getSkills()));
        vo.setCreateTime(resume.getCreateTime());
        vo.setSourceType(resume.getSourceType() == null ? SOURCE_LEGACY : resume.getSourceType());
        vo.setDocumentFormat(resume.getDocumentFormat());
        vo.setOriginalFilename(resume.getOriginalFilename());
        vo.setPageCount(resume.getPageCount());
        return vo;
    }

    @Override
    public ResumeUploadResult uploadDocument(Long userId, InputStream input, String originalFilename, long fileSize) throws Exception {
        if (fileSize <= 0) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "文件为空", "PDF_INVALID");
        }
        if (fileSize > maxBytes) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "文件大小超过限制", "PDF_TOO_LARGE");
        }
        if (originalFilename == null || !originalFilename.toLowerCase().endsWith(".pdf")) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "仅支持PDF格式", "PDF_INVALID");
        }

        byte[] bytes = input.readAllBytes();
        if (bytes.length > maxBytes) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "文件大小超过限制", "PDF_TOO_LARGE");
        }

        ResumeDocumentExtractor.ExtractResult extracted;
        try {
            extracted = documentExtractor.extract(new ByteArrayInputStream(bytes), originalFilename);
        } catch (ResumeDocumentException e) {
            String errorCode = e.getErrorCode() == null ? "PDF_INVALID" : e.getErrorCode();
            throw new BusinessException(ResultCode.PARAM_INVALID, e.getMessage(), errorCode);
        }
        String cleanedExtractedText = ResumeTextSanitizer.sanitize(extracted.extractedText);

        String sha256 = sha256Hex(bytes);
        String objectKey = "resumes/" + userId + "/" + UUID.randomUUID().toString().replace("-", "") + ".pdf";

        Resume resume = new Resume();
        resume.setUserId(userId);
        resume.setRealName(null);
        resume.setTargetJob(null);
        resume.setEducation(null);
        resume.setSkills("[]");
        resume.setSelfIntro(null);
        resume.setSourceType(SOURCE_DOCUMENT);
        resume.setDocumentFormat("PDF");
        resume.setOriginalFilename(originalFilename);
        resume.setObjectKey(objectKey);
        resume.setMimeType("application/pdf");
        resume.setFileSha256(sha256);
        resume.setFileSize((long) bytes.length);
        resume.setPageCount(extracted.pageCount);
        resume.setUploadStatus(STATUS_UPLOADING);
        resume.setCleanupStatus("NONE");
        resume.setExtractedText(cleanedExtractedText);
        resumeMapper.insert(resume);

        try {
            objectStorage.putObject(objectKey, "application/pdf", bytes.length, new ByteArrayInputStream(bytes));
        } catch (PrivateObjectStorage.StorageException e) {
            log.error("私有存储上传失败 userId={} resumeId={}", userId, resume.getId(), e);
            resumeMapper.update(null, new LambdaUpdateWrapper<Resume>()
                    .eq(Resume::getId, resume.getId())
                    .eq(Resume::getUploadStatus, STATUS_UPLOADING)
                    .set(Resume::getUploadStatus, STATUS_FAILED)
                    .set(Resume::getCleanupStatus, "PENDING")
                    .set(Resume::getUpdateTime, LocalDateTime.now()));
            throw new BusinessException(ResultCode.SERVER_ERROR, "存储服务不可用，请稍后重试", "STORAGE_UNAVAILABLE");
        }

        int ready = resumeMapper.update(null, new LambdaUpdateWrapper<Resume>()
                .eq(Resume::getId, resume.getId())
                .eq(Resume::getUploadStatus, STATUS_UPLOADING)
                .set(Resume::getUploadStatus, STATUS_READY)
                .set(Resume::getUpdateTime, LocalDateTime.now()));
        if (ready != 1) {
            throw new BusinessException(ResultCode.SERVER_ERROR, "存储服务不可用，请稍后重试", "STORAGE_UNAVAILABLE");
        }

        String createTime = resume.getCreateTime() == null
                ? LocalDateTime.now().format(TIME_FMT)
                : resume.getCreateTime().format(TIME_FMT);
        return new ResumeUploadResult(
                resume.getId(),
                SOURCE_DOCUMENT,
                "PDF",
                STATUS_READY,
                originalFilename,
                resume.getFileSize(),
                resume.getPageCount(),
                createTime);
    }

    @Override
    public InputStream getDocumentFile(Long userId, Long resumeId) throws Exception {
        Resume resume = getOwnResumeOr404(userId, resumeId);
        if (!SOURCE_DOCUMENT.equals(resume.getSourceType())
                || !STATUS_READY.equals(resume.getUploadStatus())
                || resume.getObjectKey() == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        try {
            return objectStorage.getObject(resume.getObjectKey());
        } catch (PrivateObjectStorage.StorageException e) {
            log.error("私有存储下载失败 resumeId={}", resumeId, e);
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
    }

    @Override
    public String documentTextForInterview(Long userId, Long resumeId) {
        Resume resume = getOwnResumeOr404(userId, resumeId);
        if (!SOURCE_DOCUMENT.equals(resume.getSourceType()) || !STATUS_READY.equals(resume.getUploadStatus())) {
            return null;
        }
        return resume.getExtractedText();
    }

    @Override
    public void recoverStaleUploads() {
        LocalDateTime before = LocalDateTime.now().minusMinutes(Math.max(1, staleUploadingMinutes));
        List<Resume> stale = resumeMapper.selectList(new LambdaQueryWrapper<Resume>()
                .eq(Resume::getSourceType, SOURCE_DOCUMENT)
                .eq(Resume::getUploadStatus, STATUS_UPLOADING)
                .lt(Resume::getUpdateTime, before)
                .last("LIMIT " + Math.max(1, cleanupBatchSize)));
        for (Resume resume : stale) {
            try {
                boolean exists = resume.getObjectKey() != null && objectStorage.objectExists(resume.getObjectKey());
                if (exists) {
                    resumeMapper.update(null, new LambdaUpdateWrapper<Resume>()
                            .eq(Resume::getId, resume.getId())
                            .eq(Resume::getUploadStatus, STATUS_UPLOADING)
                            .set(Resume::getUploadStatus, STATUS_READY)
                            .set(Resume::getUpdateTime, LocalDateTime.now()));
                } else {
                    resumeMapper.update(null, new LambdaUpdateWrapper<Resume>()
                            .eq(Resume::getId, resume.getId())
                            .eq(Resume::getUploadStatus, STATUS_UPLOADING)
                            .set(Resume::getUploadStatus, STATUS_FAILED)
                            .set(Resume::getCleanupStatus, "PENDING")
                            .set(Resume::getUpdateTime, LocalDateTime.now()));
                    resumeMapper.delete(new LambdaQueryWrapper<Resume>().eq(Resume::getId, resume.getId()));
                }
            } catch (Exception e) {
                log.warn("恢复UPLOADING失败 resumeId={}", resume.getId(), e);
            }
        }
    }

    @Override
    public void retryPendingCleanups() {
        List<Resume> pending = resumeMapper.selectPendingCleanup(Math.max(1, cleanupBatchSize));
        for (Resume resume : pending) {
            try {
                if (resume.getObjectKey() != null) {
                    objectStorage.deleteObject(resume.getObjectKey());
                }
                resumeMapper.updateCleanupStatus(resume.getId(), "DONE");
            } catch (Exception e) {
                log.warn("重试对象清理失败 resumeId={}", resume.getId(), e);
            }
        }
    }

    @Override
    public void retryAllPendingCleanups() {
        List<Resume> pending = resumeMapper.selectPendingCleanupAll(Math.max(1, cleanupBatchSize));
        for (Resume resume : pending) {
            try {
                if (resume.getObjectKey() != null) {
                    objectStorage.deleteObject(resume.getObjectKey());
                }
                resumeMapper.updateCleanupStatus(resume.getId(), "DONE");
            } catch (Exception e) {
                log.warn("重试对象清理失败 resumeId={}", resume.getId(), e);
            }
        }
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(digest.digest(bytes));
    }
}
