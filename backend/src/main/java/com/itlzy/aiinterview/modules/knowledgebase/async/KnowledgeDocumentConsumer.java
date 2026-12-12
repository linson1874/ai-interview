package com.itlzy.aiinterview.modules.knowledgebase.async;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.itlzy.aiinterview.infrastructure.storage.PrivateObjectStorage;
import com.itlzy.aiinterview.modules.knowledgebase.dao.DocumentChunkDao;
import com.itlzy.aiinterview.modules.knowledgebase.entity.KnowledgeDocument;
import com.itlzy.aiinterview.modules.knowledgebase.extract.KnowledgeDocumentExtractor;
import com.itlzy.aiinterview.modules.knowledgebase.extract.KnowledgeExtractException;
import com.itlzy.aiinterview.modules.knowledgebase.extract.KnowledgeExtractorRegistry;
import com.itlzy.aiinterview.modules.knowledgebase.extract.KnowledgeTextChunk;
import com.itlzy.aiinterview.modules.knowledgebase.mapper.KnowledgeDocumentMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Component
public class KnowledgeDocumentConsumer {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeDocumentConsumer.class);
    static final String STREAM_KEY = "kb:document:stream";
    private static final String GROUP = "kb-document-group";
    private static final String CONSUMER = "kb-document-consumer-1";

    private final StringRedisTemplate redisTemplate;
    private final KnowledgeDocumentMapper documentMapper;
    private final PrivateObjectStorage objectStorage;
    private final DocumentChunkDao chunkDao;
    private final EmbeddingModel embeddingModel;
    private final KnowledgeExtractorRegistry extractorRegistry;
    private final int maxAttempts;
    private final int chunkSize;
    private final int overlap;
    private final int leaseSeconds;
    private final String embeddingModelName;
    private volatile boolean groupReady;

    public KnowledgeDocumentConsumer(StringRedisTemplate redisTemplate,
                                     KnowledgeDocumentMapper documentMapper,
                                     PrivateObjectStorage objectStorage,
                                     DocumentChunkDao chunkDao,
                                     EmbeddingModel embeddingModel,
                                     KnowledgeExtractorRegistry extractorRegistry,
                                     @Value("${kb.document.max-attempts:3}") int maxAttempts,
                                     @Value("${kb.document.chunk-size:800}") int chunkSize,
                                     @Value("${kb.document.overlap:100}") int overlap,
                                     @Value("${kb.document.stream.lease-seconds:180}") int leaseSeconds,
                                     @Value("${spring.ai.openai.embedding.options.model:text-embedding-v4}") String embeddingModelName) {
        this.redisTemplate = redisTemplate;
        this.documentMapper = documentMapper;
        this.objectStorage = objectStorage;
        this.chunkDao = chunkDao;
        this.embeddingModel = embeddingModel;
        this.extractorRegistry = extractorRegistry;
        this.maxAttempts = maxAttempts;
        this.chunkSize = chunkSize;
        this.overlap = overlap;
        this.leaseSeconds = leaseSeconds;
        this.embeddingModelName = embeddingModelName;
    }

    @PostConstruct
    public void init() {
        ensureGroup();
    }

    @Scheduled(fixedDelay = 2000)
    public void poll() {
        try {
            if (!groupReady) {
                ensureGroup();
            }
            if (!groupReady) {
                return;
            }
            List<MapRecord<String, Object, Object>> msgs = redisTemplate.opsForStream().read(
                    Consumer.from(GROUP, CONSUMER),
                    StreamReadOptions.empty().count(5),
                    StreamOffset.create(STREAM_KEY, ReadOffset.lastConsumed()));
            if (msgs != null) {
                msgs.forEach(this::process);
            }
            claimPendingEntries();
        } catch (Exception e) {
            if (causeContains(e, "NOGROUP") || causeContains(e, "no such key")) {
                groupReady = false;
                return;
            }
            log.error("知识库文档轮询异常", e);
        }
    }

    static boolean causeContains(Throwable e, String token) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (String.valueOf(t.getMessage()).contains(token)) {
                return true;
            }
        }
        return false;
    }

    private void ensureGroup() {
        try {
            redisTemplate.execute((RedisCallback<Object>) connection -> {
                connection.streamCommands().xGroupCreate(
                        Objects.requireNonNull(STREAM_KEY.getBytes()),
                        GROUP,
                        ReadOffset.from("0"),
                        true);
                return null;
            });
            groupReady = true;
        } catch (Exception e) {
            if (causeContains(e, "BUSYGROUP")) {
                groupReady = true;
                return;
            }
            if (causeContains(e, "NOGROUP") || causeContains(e, "no such key")) {
                groupReady = false;
                return;
            }
            log.warn("知识库文档消费组创建失败，将在后续轮询重试: {}", e.getMessage());
        }
    }

    private void claimPendingEntries() {
        try {
            PendingMessagesSummary summary = redisTemplate.opsForStream().pending(STREAM_KEY, GROUP);
            if (summary == null || summary.getTotalPendingMessages() == 0) {
                return;
            }
            PendingMessages pending = redisTemplate.opsForStream().pending(STREAM_KEY, GROUP, Range.closed("-", "+"), 10);
            if (pending == null) {
                return;
            }
            Duration minIdle = Duration.ofSeconds(Math.max(30, leaseSeconds));
            for (PendingMessage pm : pending) {
                if (pm.getTotalDeliveryCount() >= maxAttempts) {
                    List<MapRecord<String, Object, Object>> msgs = redisTemplate.opsForStream().range(STREAM_KEY,
                            Range.closed(pm.getId().toString(), pm.getId().toString()));
                    if (msgs != null && !msgs.isEmpty()) {
                        Long documentId = parseDocumentId(msgs.get(0));
                        if (documentId != null) {
                            KnowledgeDocument doc = documentMapper.selectById(documentId);
                            if (doc != null && "PROCESSING".equals(doc.getStatus())) {
                                fail(doc, "KB_PARSE_FAILED");
                            }
                        }
                    }
                    redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, pm.getId());
                    continue;
                }
                Duration idle = pm.getElapsedTimeSinceLastDelivery();
                if (idle != null && idle.compareTo(minIdle) < 0) {
                    continue;
                }
                List<MapRecord<String, Object, Object>> reRead = redisTemplate.opsForStream().range(STREAM_KEY,
                        Range.closed(pm.getId().toString(), pm.getId().toString()));
                if (reRead != null && !reRead.isEmpty()) {
                    process(reRead.get(0));
                }
            }
        } catch (Exception e) {
            log.error("知识库文档认领 PEL 异常", e);
        }
    }

    private void process(MapRecord<String, Object, Object> msg) {
        Long documentId = parseDocumentId(msg);
        if (documentId == null) {
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            return;
        }
        KnowledgeDocument doc = documentMapper.selectById(documentId);
        if (doc == null || Integer.valueOf(1).equals(doc.getDeleted())) {
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            return;
        }
        if ("DELETING".equals(doc.getStatus()) || "DELETED".equals(doc.getStatus())) {
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            return;
        }
        if ("READY".equals(doc.getStatus()) || "FAILED".equals(doc.getStatus())) {
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            return;
        }
        if (!"PROCESSING".equals(doc.getStatus())) {
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            return;
        }

        LocalDateTime now = sec(LocalDateTime.now());
        if (doc.getLeaseUntil() != null && sec(doc.getLeaseUntil()).isAfter(now)) {
            return;
        }

        int attempts = (doc.getAttemptCount() == null ? 0 : doc.getAttemptCount()) + 1;
        if (attempts > maxAttempts) {
            fail(doc, "KB_PARSE_FAILED");
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            return;
        }

        LocalDateTime heldLease = now.plusSeconds(Math.max(30, leaseSeconds));
        int claimed = documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getId, documentId)
                .eq(KnowledgeDocument::getStatus, "PROCESSING")
                .and(w -> w.isNull(KnowledgeDocument::getLeaseUntil)
                        .or()
                        .le(KnowledgeDocument::getLeaseUntil, now))
                .set(KnowledgeDocument::getAttemptCount, attempts)
                .set(KnowledgeDocument::getLeaseUntil, heldLease)
                .set(KnowledgeDocument::getUpdateTime, now));
        if (claimed != 1) {
            return;
        }
        doc = documentMapper.selectById(documentId);
        if (doc == null || !"PROCESSING".equals(doc.getStatus())) {
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            return;
        }

        try {
            KnowledgeDocumentExtractor extractor = extractorRegistry.get(doc.getFormat());
            if (extractor == null) {
                failOwned(documentId, heldLease, "KB_FILE_INVALID");
                redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
                return;
            }
            List<KnowledgeTextChunk> chunks;
            try (InputStream in = objectStorage.getObject(doc.getObjectKey())) {
                chunks = extractor.extract(in, chunkSize, overlap);
            }
            heldLease = renewLease(documentId, heldLease);
            if (heldLease == null) {
                log.warn("知识库文档丢失租约，中止写入 docId={}", documentId);
                return;
            }
            EmbedResult embedResult = embedAll(documentId, heldLease, chunks);
            if (embedResult == null) {
                log.warn("知识库文档 embedding 中止（丢失租约） docId={}", documentId);
                return;
            }
            heldLease = renewLease(documentId, embedResult.leaseUntil());
            if (heldLease == null) {
                log.warn("知识库文档丢失租约，跳过 replaceChunks docId={}", documentId);
                return;
            }
            chunkDao.replaceChunks(documentId, doc.getUserId(), embeddingModelName, chunks, embedResult.embeddings());

            heldLease = sec(heldLease);
            int ready = documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                    .eq(KnowledgeDocument::getId, documentId)
                    .eq(KnowledgeDocument::getStatus, "PROCESSING")
                    .eq(KnowledgeDocument::getLeaseUntil, heldLease)
                    .set(KnowledgeDocument::getStatus, "READY")
                    .set(KnowledgeDocument::getChunkCount, chunks.size())
                    .set(KnowledgeDocument::getFailureCode, null)
                    .set(KnowledgeDocument::getFailureMessage, null)
                    .set(KnowledgeDocument::getLeaseUntil, null)
                    .set(KnowledgeDocument::getUpdateTime, sec(LocalDateTime.now())));
            if (ready != 1) {
                // 仅当本消费者仍持有租约时，才回滚自己刚写入的分块；否则说明新消费者已接手
                if (stillOwns(documentId, heldLease)) {
                    chunkDao.deleteByDocumentId(doc.getUserId(), documentId);
                }
                redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
                return;
            }
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            log.info("知识库文档就绪 docId={} chunks={}", documentId, chunks.size());
        } catch (KnowledgeExtractException e) {
            failOwned(documentId, heldLease, e.getErrorCode());
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
        } catch (PrivateObjectStorage.StorageException e) {
            failOwned(documentId, heldLease, "STORAGE_UNAVAILABLE");
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
        } catch (Exception e) {
            if (isRetryable(e) && attempts < maxAttempts) {
                log.warn("知识库文档可重试 docId={} attempts={}", documentId, attempts);
                return;
            }
            log.error("知识库文档解析失败 docId={}", documentId, e);
            failOwned(documentId, heldLease, classifyFailure(e));
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
        }
    }

    private EmbedResult embedAll(Long documentId, LocalDateTime heldLease, List<KnowledgeTextChunk> chunks) {
        List<float[]> out = new ArrayList<>(chunks.size());
        LocalDateTime lease = heldLease;
        for (int i = 0; i < chunks.size(); i++) {
            if (i > 0 && i % 8 == 0) {
                lease = renewLease(documentId, lease);
                if (lease == null) {
                    return null;
                }
            }
            float[] vec = embeddingModel.embed(chunks.get(i).content());
            if (vec == null || vec.length != 1024) {
                throw new IllegalStateException("EMBEDDING_DIM_MISMATCH");
            }
            out.add(vec);
        }
        return new EmbedResult(out, lease);
    }

    private record EmbedResult(List<float[]> embeddings, LocalDateTime leaseUntil) {}

    private LocalDateTime renewLease(Long documentId, LocalDateTime heldLease) {
        if (heldLease == null) {
            return null;
        }
        LocalDateTime expected = sec(heldLease);
        LocalDateTime next = sec(LocalDateTime.now().plusSeconds(Math.max(30, leaseSeconds)));
        int n = documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getId, documentId)
                .eq(KnowledgeDocument::getStatus, "PROCESSING")
                .eq(KnowledgeDocument::getLeaseUntil, expected)
                .set(KnowledgeDocument::getLeaseUntil, next)
                .set(KnowledgeDocument::getUpdateTime, sec(LocalDateTime.now())));
        return n == 1 ? next : null;
    }

    private boolean stillOwns(Long documentId, LocalDateTime heldLease) {
        if (heldLease == null) {
            return false;
        }
        KnowledgeDocument doc = documentMapper.selectById(documentId);
        if (doc == null || !"PROCESSING".equals(doc.getStatus()) || doc.getLeaseUntil() == null) {
            return false;
        }
        return sec(heldLease).equals(sec(doc.getLeaseUntil()));
    }

    /** MySQL DATETIME 秒精度：写入/比较前统一截到秒，避免纳秒导致续约 CAS 失败 */
    private static LocalDateTime sec(LocalDateTime t) {
        return t == null ? null : t.truncatedTo(ChronoUnit.SECONDS);
    }

    private void fail(KnowledgeDocument doc, String code) {
        documentMapper.update(null, new LambdaUpdateWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getId, doc.getId())
                .eq(KnowledgeDocument::getStatus, "PROCESSING")
                .set(KnowledgeDocument::getStatus, "FAILED")
                .set(KnowledgeDocument::getFailureCode, code)
                .set(KnowledgeDocument::getFailureMessage, fixedFailureMessage(code))
                .set(KnowledgeDocument::getLeaseUntil, null)
                .set(KnowledgeDocument::getUpdateTime, LocalDateTime.now()));
    }

    private void failOwned(Long documentId, LocalDateTime heldLease, String code) {
        LambdaUpdateWrapper<KnowledgeDocument> w = new LambdaUpdateWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getId, documentId)
                .eq(KnowledgeDocument::getStatus, "PROCESSING")
                .set(KnowledgeDocument::getStatus, "FAILED")
                .set(KnowledgeDocument::getFailureCode, code)
                .set(KnowledgeDocument::getFailureMessage, fixedFailureMessage(code))
                .set(KnowledgeDocument::getLeaseUntil, null)
                .set(KnowledgeDocument::getUpdateTime, LocalDateTime.now());
        if (heldLease != null) {
            w.eq(KnowledgeDocument::getLeaseUntil, heldLease);
        }
        documentMapper.update(null, w);
    }

    private Long parseDocumentId(MapRecord<String, Object, Object> msg) {
        Object raw = msg.getValue().get("documentId");
        if (raw == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(raw));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private boolean isRetryable(Exception e) {
        if (hasNonTransient(e)) {
            return false;
        }
        if (e instanceof java.net.SocketTimeoutException
                || e instanceof java.net.ConnectException
                || e instanceof java.io.IOException) {
            return true;
        }
        Throwable cause = e.getCause();
        while (cause != null) {
            if (cause instanceof java.net.SocketTimeoutException
                    || cause instanceof java.net.ConnectException
                    || cause instanceof java.io.IOException) {
                return true;
            }
            cause = cause.getCause();
        }
        String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        return msg.contains("超时") || msg.contains("timeout")
                || msg.contains("连接") || msg.contains("connection") || msg.contains("reset");
    }

    private boolean hasNonTransient(Throwable t) {
        while (t != null) {
            if (t instanceof NonTransientAiException || "NonTransientAiException".equals(t.getClass().getSimpleName())) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    private String classifyFailure(Exception e) {
        String msg = e.getMessage() == null ? "" : e.getMessage();
        if (msg.contains("CHUNK_OVERFLOW")) {
            return "KB_PARSE_FAILED";
        }
        if (msg.contains("EMBEDDING") || msg.contains("dimension")) {
            return "EMBEDDING_FAILED";
        }
        if (hasNonTransient(e)) {
            return "EMBEDDING_FAILED";
        }
        return "KB_PARSE_FAILED";
    }

    private static String fixedFailureMessage(String code) {
        if (code == null) {
            return "解析失败，请重试";
        }
        return switch (code) {
            case "KB_FILE_INVALID" -> "文件无效或不支持的格式";
            case "KB_FILE_ENCRYPTED" -> "文件已加密，无法解析";
            case "KB_PAGE_LIMIT" -> "页数超过限制";
            case "KB_EMPTY_TEXT" -> "未能提取到足够文本";
            case "STORAGE_UNAVAILABLE" -> "原件不可用，请重新上传";
            case "EMBEDDING_FAILED" -> "向量化失败，请重试";
            default -> "解析失败，请重试";
        };
    }
}
