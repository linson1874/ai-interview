package com.itlzy.aiinterview.modules.knowledgebase.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.itlzy.aiinterview.common.BusinessException;
import com.itlzy.aiinterview.common.PageVO;
import com.itlzy.aiinterview.common.ResultCode;
import com.itlzy.aiinterview.infrastructure.storage.PrivateObjectStorage;
import com.itlzy.aiinterview.modules.knowledgebase.dao.DocumentChunkDao;
import com.itlzy.aiinterview.modules.knowledgebase.entity.KnowledgeDocument;
import com.itlzy.aiinterview.modules.knowledgebase.mapper.KnowledgeDocumentMapper;
import com.itlzy.aiinterview.modules.knowledgebase.service.KnowledgeDocumentService;
import com.itlzy.aiinterview.modules.knowledgebase.vo.KnowledgeDocumentVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class KnowledgeDocumentServiceImpl implements KnowledgeDocumentService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeDocumentServiceImpl.class);
    private static final String STREAM_KEY = "kb:document:stream";
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> CATEGORIES = Set.of("岗位题库", "公司真题", "通用知识", "行为面试");
    private static final DefaultRedisScript<Long> CLEAR_OWN_BLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final KnowledgeDocumentMapper documentMapper;
    private final PrivateObjectStorage objectStorage;
    private final StringRedisTemplate redisTemplate;
    private final DocumentChunkDao chunkDao;
    private final long maxBytes;
    private final int staleUploadingMinutes;
    private final int orphanBatchSize;
    private final int cleanupBatchSize;
    private final int leaseSeconds;

    public KnowledgeDocumentServiceImpl(KnowledgeDocumentMapper documentMapper,
                                        PrivateObjectStorage objectStorage,
                                        StringRedisTemplate redisTemplate,
                                        DocumentChunkDao chunkDao,
                                        @Value("${kb.document.max-bytes:10485760}") long maxBytes,
                                        @Value("${kb.document.stale-uploading-minutes:10}") int staleUploadingMinutes,
                                        @Value("${kb.document.stream.orphan-batch-size:20}") int orphanBatchSize,
                                        @Value("${kb.document.cleanup.batch-size:20}") int cleanupBatchSize,
                                        @Value("${kb.document.stream.lease-seconds:180}") int leaseSeconds) {
        this.documentMapper = documentMapper;
        this.objectStorage = objectStorage;
        this.redisTemplate = redisTemplate;
        this.chunkDao = chunkDao;
        this.maxBytes = maxBytes;
        this.staleUploadingMinutes = staleUploadingMinutes;
        this.orphanBatchSize = orphanBatchSize;
        this.cleanupBatchSize = cleanupBatchSize;
        this.leaseSeconds = leaseSeconds;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public KnowledgeDocumentVO upload(Long userId, MultipartFile file, String category) throws Exception {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "文件为空", "KB_FILE_INVALID");
        }
        long size = file.getSize();
        if (size <= 0) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "文件为空", "KB_FILE_INVALID");
        }
        if (size > maxBytes) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "文件大小不能超过10MB", "KB_FILE_TOO_LARGE");
        }

        String original = file.getOriginalFilename() == null ? "document" : file.getOriginalFilename();
        String safeName = original.replace("\\", "/");
        int slash = safeName.lastIndexOf('/');
        if (slash >= 0) {
            safeName = safeName.substring(slash + 1);
        }
        if (safeName.isBlank()) {
            safeName = "document";
        }

        DetectedFormat detected = detectFormat(safeName, file.getBytes());
        String resolvedCategory = resolveCategory(category);
        String objectKey = "kb/" + userId + "/" + UUID.randomUUID().toString().replace("-", "") + detected.ext;

        KnowledgeDocument doc = new KnowledgeDocument();
        doc.setUserId(userId);
        doc.setName(safeName);
        doc.setFileName(safeName);
        doc.setFormat(detected.format);
        doc.setCategory(resolvedCategory);
        doc.setFileSize(size);
        doc.setObjectKey(objectKey);
        doc.setMimeType(detected.mime);
        doc.setStatus("UPLOADING");
        doc.setChunkCount(0);
        doc.setAttemptCount(0);
        doc.setCleanupStatus("NONE");
        doc.setDeleted(0);
        documentMapper.insert(doc);

        try {
            objectStorage.putObject(objectKey, detected.mime, size, new ByteArrayInputStream(file.getBytes()));
        } catch (PrivateObjectStorage.StorageException e) {
            log.error("知识库原件上传失败 userId={} docId={}", userId, doc.getId(), e);
            // put 失败时原件未写入，不挂清理任务，避免误把 FAILED 当成已删清理
            documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                    .eq(KnowledgeDocument::getId, doc.getId())
                    .set(KnowledgeDocument::getStatus, "FAILED")
                    .set(KnowledgeDocument::getFailureCode, "STORAGE_UNAVAILABLE")
                    .set(KnowledgeDocument::getFailureMessage, "存储服务不可用，请稍后重试")
                    .set(KnowledgeDocument::getCleanupStatus, "NONE")
                    .set(KnowledgeDocument::getUpdateTime, LocalDateTime.now()));
            throw new BusinessException(ResultCode.SERVER_ERROR, "存储服务不可用，请稍后重试", "STORAGE_UNAVAILABLE");
        }

        int moved = documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getId, doc.getId())
                .eq(KnowledgeDocument::getStatus, "UPLOADING")
                .set(KnowledgeDocument::getStatus, "PROCESSING")
                .set(KnowledgeDocument::getLeaseUntil, null)
                .set(KnowledgeDocument::getUpdateTime, LocalDateTime.now()));
        if (moved != 1) {
            // put 已成功但状态未切到 PROCESSING：挂清理，避免孤儿对象
            documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                    .eq(KnowledgeDocument::getId, doc.getId())
                    .set(KnowledgeDocument::getStatus, "FAILED")
                    .set(KnowledgeDocument::getFailureCode, "KB_UPLOAD_FAILED")
                    .set(KnowledgeDocument::getFailureMessage, "上传状态更新失败，请重新上传")
                    .set(KnowledgeDocument::getDeleted, 1)
                    .set(KnowledgeDocument::getCleanupStatus, "PENDING")
                    .set(KnowledgeDocument::getUpdateTime, LocalDateTime.now()));
            throw new BusinessException(ResultCode.SERVER_ERROR, "上传状态更新失败", "KB_UPLOAD_FAILED");
        }

        Long documentId = doc.getId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    redisTemplate.opsForStream().add(STREAM_KEY, Map.of("documentId", documentId.toString()));
                } catch (Exception e) {
                    log.warn("知识库解析入队失败，等待孤儿扫描 docId={}", documentId, e);
                }
            }
        });

        doc.setStatus("PROCESSING");
        return toVo(doc);
    }

    @Override
    public PageVO<KnowledgeDocumentVO> page(Long userId, long page, long size, String keyword, String category, String status) {
        if (page < 1) page = 1;
        if (size < 1) size = 10;
        if (size > 50) size = 50;

        LambdaQueryWrapper<KnowledgeDocument> q = new LambdaQueryWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getUserId, userId)
                .ne(KnowledgeDocument::getStatus, "DELETED")
                .orderByDesc(KnowledgeDocument::getCreateTime)
                .orderByDesc(KnowledgeDocument::getId);
        if (keyword != null && !keyword.isBlank()) {
            q.like(KnowledgeDocument::getFileName, keyword.trim());
        }
        if (category != null && !category.isBlank()) {
            q.eq(KnowledgeDocument::getCategory, category.trim());
        }
        if (status != null && !status.isBlank()) {
            q.eq(KnowledgeDocument::getStatus, status.trim());
        }
        Page<KnowledgeDocument> mpPage = documentMapper.selectPage(new Page<>(page, size), q);
        return PageVO.of(mpPage, this::toVo);
    }

    @Override
    public KnowledgeDocumentVO detail(Long userId, Long id) {
        KnowledgeDocument doc = getOwnOrNull(userId, id);
        if (doc == null || "DELETED".equals(doc.getStatus()) || "DELETING".equals(doc.getStatus())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        return toVo(doc);
    }

    @Override
    public InputStream openFile(Long userId, Long id) throws Exception {
        KnowledgeDocument doc = getOwnOrNull(userId, id);
        if (doc == null || !"READY".equals(doc.getStatus()) || doc.getObjectKey() == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        try {
            return objectStorage.getObject(doc.getObjectKey());
        } catch (PrivateObjectStorage.StorageException e) {
            log.error("知识库原件下载失败 docId={}", id, e);
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
    }

    @Override
    public KnowledgeDocumentVO fileMeta(Long userId, Long id) {
        KnowledgeDocument doc = getOwnOrNull(userId, id);
        if (doc == null || !"READY".equals(doc.getStatus())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        return toVo(doc);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long userId, Long id) {
        KnowledgeDocument doc = documentMapper.selectOne(new LambdaQueryWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getId, id)
                .eq(KnowledgeDocument::getUserId, userId));
        if (doc == null || Integer.valueOf(1).equals(doc.getDeleted()) || "DELETED".equals(doc.getStatus())) {
            return;
        }
        // fail-closed：SETNX 写入唯一 token，禁止并发覆盖；Redis 不可用则拒绝删除
        String blockKey = "kb:document:blocked:" + id;
        String blockToken = UUID.randomUUID().toString().replace("-", "");
        boolean acquired;
        try {
            Boolean ok = redisTemplate.opsForValue().setIfAbsent(blockKey, blockToken, Duration.ofDays(7));
            acquired = Boolean.TRUE.equals(ok);
        } catch (Exception e) {
            log.error("知识库删除封锁标记失败 docId={}", id, e);
            throw new BusinessException(ResultCode.SERVER_ERROR, "删除暂时不可用，请稍后重试", "KB_DELETE_BLOCK_FAILED");
        }
        if (!acquired) {
            KnowledgeDocument again = documentMapper.selectOne(new LambdaQueryWrapper<KnowledgeDocument>()
                    .eq(KnowledgeDocument::getId, id)
                    .eq(KnowledgeDocument::getUserId, userId));
            if (again == null || Integer.valueOf(1).equals(again.getDeleted())
                    || "DELETED".equals(again.getStatus()) || "DELETING".equals(again.getStatus())) {
                return;
            }
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "删除进行中，请稍后重试", "KB_DELETE_CONFLICT");
        }
        // 仅在事务完成后清理：回滚时原子比较删除自己的 token，不在异常分支提前清
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) {
                        clearOwnBlock(blockKey, blockToken, id);
                    }
                }
            });
        } else {
            // 无事务同步时兜底：失败路径自行清自己的 token
            try {
                documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                        .eq(KnowledgeDocument::getId, id)
                        .eq(KnowledgeDocument::getUserId, userId)
                        .set(KnowledgeDocument::getStatus, "DELETING")
                        .set(KnowledgeDocument::getDeleted, 1)
                        .set(KnowledgeDocument::getCleanupStatus, "PENDING")
                        .set(KnowledgeDocument::getUpdateTime, LocalDateTime.now()));
            } catch (RuntimeException e) {
                clearOwnBlock(blockKey, blockToken, id);
                throw e;
            }
            return;
        }
        documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getId, id)
                .eq(KnowledgeDocument::getUserId, userId)
                .set(KnowledgeDocument::getStatus, "DELETING")
                .set(KnowledgeDocument::getDeleted, 1)
                .set(KnowledgeDocument::getCleanupStatus, "PENDING")
                .set(KnowledgeDocument::getUpdateTime, LocalDateTime.now()));
        // PG 分块 + 对象清理由后台扫描完成；此处只保证立即不可用
    }

    /** 原子比较后删除：仅当值仍为自己的 token 时才 DEL */
    private void clearOwnBlock(String blockKey, String blockToken, Long docId) {
        try {
            redisTemplate.execute(CLEAR_OWN_BLOCK_SCRIPT, Collections.singletonList(blockKey), blockToken);
        } catch (Exception cleanupEx) {
            log.warn("知识库删除清封锁失败 docId={}", docId, cleanupEx);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public KnowledgeDocumentVO retry(Long userId, Long id) {
        KnowledgeDocument doc = getOwnOrNull(userId, id);
        if (doc == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        if (!"FAILED".equals(doc.getStatus())) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "仅失败资料可重试", "KB_RETRY_CONFLICT");
        }
        int moved = documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getId, id)
                .eq(KnowledgeDocument::getUserId, userId)
                .eq(KnowledgeDocument::getStatus, "FAILED")
                .eq(KnowledgeDocument::getDeleted, 0)
                .set(KnowledgeDocument::getStatus, "PROCESSING")
                .set(KnowledgeDocument::getAttemptCount, 0)
                .set(KnowledgeDocument::getLeaseUntil, null)
                .set(KnowledgeDocument::getFailureCode, null)
                .set(KnowledgeDocument::getFailureMessage, null)
                .set(KnowledgeDocument::getUpdateTime, LocalDateTime.now()));
        if (moved != 1) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "仅失败资料可重试", "KB_RETRY_CONFLICT");
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    redisTemplate.opsForStream().add(STREAM_KEY, Map.of("documentId", id.toString()));
                } catch (Exception e) {
                    log.warn("知识库重试入队失败 docId={}", id, e);
                }
            }
        });
        doc.setStatus("PROCESSING");
        doc.setAttemptCount(0);
        doc.setLeaseUntil(null);
        doc.setFailureCode(null);
        doc.setFailureMessage(null);
        return toVo(doc);
    }

    @Override
    public KnowledgeDocumentVO requireReady(Long userId, Long id) {
        KnowledgeDocument doc = getOwnOrNull(userId, id);
        if (doc == null || "DELETED".equals(doc.getStatus()) || "DELETING".equals(doc.getStatus())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "资源不存在或已删除");
        }
        if (!"READY".equals(doc.getStatus())) {
            throw new BusinessException(ResultCode.BUSINESS_FAIL, "资料尚未就绪", "KB_NOT_READY");
        }
        return toVo(doc);
    }

    @Override
    public void recoverStaleUploads() {
        LocalDateTime before = LocalDateTime.now().minusMinutes(Math.max(1, staleUploadingMinutes));
        List<KnowledgeDocument> stale = documentMapper.selectList(new LambdaQueryWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getStatus, "UPLOADING")
                .lt(KnowledgeDocument::getUpdateTime, before)
                .last("LIMIT " + Math.max(1, cleanupBatchSize)));
        for (KnowledgeDocument doc : stale) {
            try {
                boolean exists = doc.getObjectKey() != null && objectStorage.objectExists(doc.getObjectKey());
                if (exists) {
                    int moved = documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                            .eq(KnowledgeDocument::getId, doc.getId())
                            .eq(KnowledgeDocument::getStatus, "UPLOADING")
                            .set(KnowledgeDocument::getStatus, "PROCESSING")
                            .set(KnowledgeDocument::getLeaseUntil, null)
                            .set(KnowledgeDocument::getUpdateTime, LocalDateTime.now()));
                    if (moved == 1) {
                        redisTemplate.opsForStream().add(STREAM_KEY, Map.of("documentId", doc.getId().toString()));
                    }
                } else {
                    documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                            .eq(KnowledgeDocument::getId, doc.getId())
                            .eq(KnowledgeDocument::getStatus, "UPLOADING")
                            .set(KnowledgeDocument::getStatus, "FAILED")
                            .set(KnowledgeDocument::getFailureCode, "STORAGE_UNAVAILABLE")
                            .set(KnowledgeDocument::getFailureMessage, "原件未写入存储")
                            .set(KnowledgeDocument::getCleanupStatus, "NONE")
                            .set(KnowledgeDocument::getUpdateTime, LocalDateTime.now()));
                }
            } catch (Exception e) {
                log.warn("恢复知识库 UPLOADING 失败 docId={}", doc.getId(), e);
            }
        }
    }

    @Override
    public void requeueOrphans() {
        LocalDateTime now = LocalDateTime.now();
        // 仅补投租约已过期/无租约的 PROCESSING，避免与活跃消费者叠跑
        List<KnowledgeDocument> orphans = documentMapper.selectList(new LambdaQueryWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getStatus, "PROCESSING")
                .and(w -> w.isNull(KnowledgeDocument::getLeaseUntil)
                        .or()
                        .le(KnowledgeDocument::getLeaseUntil, now))
                .lt(KnowledgeDocument::getUpdateTime, now.minusSeconds(Math.max(30, leaseSeconds)))
                .orderByAsc(KnowledgeDocument::getId)
                .last("LIMIT " + Math.max(1, orphanBatchSize)));
        for (KnowledgeDocument doc : orphans) {
            try {
                redisTemplate.opsForStream().add(STREAM_KEY, Map.of("documentId", doc.getId().toString()));
            } catch (Exception e) {
                log.warn("知识库孤儿补投失败 docId={}", doc.getId(), e);
            }
        }
    }

    @Override
    public void retryPendingCleanups() {
        List<KnowledgeDocument> pending = documentMapper.selectPendingCleanup(Math.max(1, cleanupBatchSize));
        for (KnowledgeDocument doc : pending) {
            try {
                chunkDao.deleteByDocumentId(doc.getUserId(), doc.getId());
                if (doc.getObjectKey() != null) {
                    objectStorage.deleteObject(doc.getObjectKey());
                }
                documentMapper.updateCleanupDone(doc.getId(), "DONE", "DELETED");
            } catch (Exception e) {
                log.warn("知识库清理重试失败 docId={}", doc.getId(), e);
            }
        }
    }

    private KnowledgeDocument getOwnOrNull(Long userId, Long id) {
        return documentMapper.selectOne(new LambdaQueryWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getId, id)
                .eq(KnowledgeDocument::getUserId, userId)
                .eq(KnowledgeDocument::getDeleted, 0));
    }

    private KnowledgeDocumentVO toVo(KnowledgeDocument doc) {
        KnowledgeDocumentVO vo = new KnowledgeDocumentVO();
        vo.setId(doc.getId());
        vo.setName(doc.getName());
        vo.setFileName(doc.getFileName());
        vo.setFormat(doc.getFormat());
        vo.setCategory(doc.getCategory());
        vo.setFileSize(doc.getFileSize());
        vo.setStatus(doc.getStatus());
        vo.setChunkCount(doc.getChunkCount() == null ? 0 : doc.getChunkCount());
        vo.setCreateTime(doc.getCreateTime() == null ? LocalDateTime.now().format(TIME_FMT) : doc.getCreateTime().format(TIME_FMT));
        vo.setFailureCode(doc.getFailureCode());
        vo.setFailureMessage(doc.getFailureMessage());
        return vo;
    }

    private String resolveCategory(String category) {
        if (category == null || category.isBlank()) {
            return "通用知识";
        }
        String trimmed = category.trim();
        if (!CATEGORIES.contains(trimmed)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "分类无效", "KB_CATEGORY_INVALID");
        }
        return trimmed;
    }

    private DetectedFormat detectFormat(String fileName, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "文件为空", "KB_FILE_INVALID");
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pdf")) {
            if (bytes.length < 4 || bytes[0] != '%' || bytes[1] != 'P' || bytes[2] != 'D' || bytes[3] != 'F') {
                throw new BusinessException(ResultCode.PARAM_INVALID, "PDF文件无效", "KB_FILE_INVALID");
            }
            return new DetectedFormat("PDF", ".pdf", "application/pdf");
        }
        if (lower.endsWith(".docx")) {
            // DOCX = ZIP (PK)
            if (bytes.length < 2 || bytes[0] != 'P' || bytes[1] != 'K') {
                throw new BusinessException(ResultCode.PARAM_INVALID, "DOCX文件无效", "KB_FILE_INVALID");
            }
            return new DetectedFormat("DOCX", ".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        }
        if (lower.endsWith(".txt")) {
            return new DetectedFormat("TXT", ".txt", "text/plain");
        }
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) {
            return new DetectedFormat("MD", lower.endsWith(".markdown") ? ".markdown" : ".md", "text/markdown");
        }
        throw new BusinessException(ResultCode.PARAM_INVALID, "仅支持 PDF/DOCX/TXT/Markdown", "KB_FILE_INVALID");
    }

    private record DetectedFormat(String format, String ext, String mime) {}
}
