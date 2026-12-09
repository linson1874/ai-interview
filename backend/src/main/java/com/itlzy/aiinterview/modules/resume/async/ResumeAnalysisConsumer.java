package com.itlzy.aiinterview.modules.resume.async;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.itlzy.aiinterview.modules.ai.service.AiService;
import com.itlzy.aiinterview.modules.ai.vo.ResumeAnalysisReportSchema;
import com.itlzy.aiinterview.modules.resume.entity.Resume;
import com.itlzy.aiinterview.modules.resume.entity.ResumeAnalysis;
import com.itlzy.aiinterview.modules.resume.mapper.ResumeAnalysisMapper;
import com.itlzy.aiinterview.modules.resume.mapper.ResumeMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 简历分析任务消费者（合同12）
 */
@Component
public class ResumeAnalysisConsumer {

    private static final Logger log = LoggerFactory.getLogger(ResumeAnalysisConsumer.class);

    private final StringRedisTemplate redisTemplate;
    private final ResumeAnalysisMapper analysisMapper;
    private final ResumeMapper resumeMapper;
    private final AiService aiService;
    private final ObjectMapper objectMapper;
    private final int leaseSeconds;
    private final int maxDeliveries;

    private static final String STREAM_KEY = "resume:analysis:stream";
    private static final String GROUP = "analysis-group";
    private static final String CONSUMER = "analysis-consumer-1";

    public ResumeAnalysisConsumer(StringRedisTemplate redisTemplate,
                                  ResumeAnalysisMapper analysisMapper,
                                  ResumeMapper resumeMapper,
                                  AiService aiService,
                                  ObjectMapper objectMapper,
                                  @Value("${resume.analysis.lease-seconds:180}") int leaseSeconds,
                                  @Value("${resume.analysis.max-deliveries:3}") int maxDeliveries) {
        this.redisTemplate = redisTemplate;
        this.analysisMapper = analysisMapper;
        this.resumeMapper = resumeMapper;
        this.aiService = aiService;
        this.objectMapper = objectMapper;
        this.leaseSeconds = leaseSeconds;
        this.maxDeliveries = maxDeliveries;
    }

    @PostConstruct
    public void init() {
        ensureGroup();
    }

    private void ensureGroup() {
        try {
            redisTemplate.opsForStream().createGroup(STREAM_KEY, ReadOffset.from("0"), GROUP);
        } catch (Exception e) {
            if (e.getMessage() != null && e.getMessage().contains("BUSYGROUP")) {
                log.info("分析消费组已存在");
            }
        }
    }

    @Scheduled(fixedDelay = 2000)
    public void poll() {
        try {
            List<MapRecord<String, Object, Object>> msgs = redisTemplate.opsForStream().read(
                    Consumer.from(GROUP, CONSUMER),
                    StreamReadOptions.empty().count(10),
                    StreamOffset.create(STREAM_KEY, ReadOffset.lastConsumed()));
            if (msgs != null) {
                msgs.forEach(this::process);
            }
            claimPendingEntries();
        } catch (Exception e) {
            log.error("分析轮询异常", e);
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
            for (PendingMessage pm : pending) {
                if (pm.getTotalDeliveryCount() >= maxDeliveries) {
                    // 从消息体取 analysisId
                    List<MapRecord<String, Object, Object>> msgs = redisTemplate.opsForStream().range(STREAM_KEY,
                            org.springframework.data.domain.Range.closed(pm.getId().toString(), pm.getId().toString()));
                    if (msgs != null && !msgs.isEmpty()) {
                        Long analysisId = Long.valueOf(String.valueOf(msgs.get(0).getValue().get("analysisId")));
                        ResumeAnalysis task = analysisMapper.selectById(analysisId);
                        if (task != null) {
                            fail(task, "ANALYSIS_FAILED", "分析超时，请重试");
                        }
                    }
                    redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, pm.getId());
                    continue;
                }
                // 简单重读策略：直接按 ID 范围读取（Spring Data Redis 无标准 claim 返回值）
                List<MapRecord<String, Object, Object>> reRead = redisTemplate.opsForStream().range(STREAM_KEY,
                        org.springframework.data.domain.Range.closed(pm.getId().toString(), pm.getId().toString()));
                if (reRead != null && !reRead.isEmpty()) {
                    process(reRead.get(0));
                }
            }
        } catch (Exception e) {
            log.error("认领 PEL 异常", e);
        }
    }

    private void process(MapRecord<String, Object, Object> msg) {
        Long analysisId = Long.valueOf(String.valueOf(msg.getValue().get("analysisId")));
        ResumeAnalysis task = analysisMapper.selectById(analysisId);
        if (task == null || (task.getDeleted() != null && task.getDeleted() == 1)) {
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            return;
        }
        if ("SUCCEEDED".equals(task.getStatus()) || "FAILED".equals(task.getStatus())) {
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            return;
        }

        int deliveries = (task.getDeliveryCount() == null ? 0 : task.getDeliveryCount()) + 1;
        if (deliveries > maxDeliveries) {
            fail(task, "ANALYSIS_FAILED", "分析超时，请重试");
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        if ("ANALYZING".equals(task.getStatus())
                && task.getLeaseUntil() != null
                && task.getLeaseUntil().isAfter(now)) {
            return;
        }

        int claimed = analysisMapper.update(null, new LambdaUpdateWrapper<ResumeAnalysis>()
                .eq(ResumeAnalysis::getId, analysisId)
                .in(ResumeAnalysis::getStatus, List.of("QUEUED", "ANALYZING"))
                .and(w -> w.isNull(ResumeAnalysis::getLeaseUntil)
                        .or()
                        .le(ResumeAnalysis::getLeaseUntil, now)
                        .or()
                        .eq(ResumeAnalysis::getStatus, "QUEUED"))
                .set(ResumeAnalysis::getStatus, "ANALYZING")
                .set(ResumeAnalysis::getStage, "SCORING")
                .set(ResumeAnalysis::getProgress, 15)
                .set(ResumeAnalysis::getDeliveryCount, deliveries)
                .set(ResumeAnalysis::getLeaseUntil, now.plusSeconds(Math.max(30, leaseSeconds)))
                .set(ResumeAnalysis::getUpdateTime, now));
        if (claimed != 1) {
            return;
        }

        task = analysisMapper.selectById(analysisId);
        if (task == null) {
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            return;
        }

        try {
            if (task.getExtractedTextSnapshot() == null || task.getExtractedTextSnapshot().isBlank()) {
                fail(task, "FILE_UNAVAILABLE", "简历文本快照不可用");
                redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
                return;
            }

            ResumeAnalysisReportSchema schema = aiService.generateResumeAnalysis(task.getExtractedTextSnapshot());

            int assembling = analysisMapper.update(null, new LambdaUpdateWrapper<ResumeAnalysis>()
                    .eq(ResumeAnalysis::getId, analysisId)
                    .eq(ResumeAnalysis::getStatus, "ANALYZING")
                    .set(ResumeAnalysis::getStage, "ASSEMBLING")
                    .set(ResumeAnalysis::getProgress, 60)
                    .set(ResumeAnalysis::getLeaseUntil, LocalDateTime.now().plusSeconds(Math.max(30, leaseSeconds)))
                    .set(ResumeAnalysis::getUpdateTime, LocalDateTime.now()));
            if (assembling != 1) {
                redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
                return;
            }

            Resume resume = resumeMapper.selectById(task.getResumeId());
            if (resume == null) {
                fail(task, "FILE_UNAVAILABLE", "简历已删除");
                redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
                return;
            }

            String json = objectMapper.writeValueAsString(schema);
            int succeeded = analysisMapper.update(null, new LambdaUpdateWrapper<ResumeAnalysis>()
                    .eq(ResumeAnalysis::getId, analysisId)
                    .eq(ResumeAnalysis::getStatus, "ANALYZING")
                    .set(ResumeAnalysis::getReportJson, json)
                    .set(ResumeAnalysis::getStatus, "SUCCEEDED")
                    .set(ResumeAnalysis::getStage, "COMPLETED")
                    .set(ResumeAnalysis::getProgress, 100)
                    .set(ResumeAnalysis::getFailureCode, null)
                    .set(ResumeAnalysis::getFailureMessage, null)
                    .set(ResumeAnalysis::getLeaseUntil, null)
                    .set(ResumeAnalysis::getUpdateTime, LocalDateTime.now()));
            if (succeeded != 1) {
                redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
                return;
            }

            syncTargetJob(task.getResumeId(), schema.getTargetJob());
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            log.info("分析任务完成 analysisId={}", analysisId);

        } catch (Exception e) {
            if (isRetryable(e) && deliveries < maxDeliveries) {
                analysisMapper.update(null, new LambdaUpdateWrapper<ResumeAnalysis>()
                        .eq(ResumeAnalysis::getId, analysisId)
                        .set(ResumeAnalysis::getStatus, "QUEUED")
                        .set(ResumeAnalysis::getStage, "QUEUED")
                        .set(ResumeAnalysis::getLeaseUntil, (LocalDateTime) null)
                        .set(ResumeAnalysis::getUpdateTime, LocalDateTime.now()));
                log.warn("分析任务可重试 analysisId={} deliveries={}", analysisId, deliveries);
            } else {
                String code = classifyFailure(e);
                String message = safeMessage(e);
                log.error("分析任务失败 analysisId={} code={}", analysisId, code, e);
                fail(task, code, message);
                redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, msg.getId());
            }
        }
    }

    private void syncTargetJob(Long resumeId, String targetJob) {
        if (resumeId == null) {
            return;
        }
        resumeMapper.update(null, new LambdaUpdateWrapper<Resume>()
                .eq(Resume::getId, resumeId)
                .set(Resume::getTargetJob, (targetJob == null || targetJob.isBlank()) ? null : targetJob.trim())
                .set(Resume::getUpdateTime, LocalDateTime.now()));
    }

    private void fail(ResumeAnalysis task, String failureCode, String failureMessage) {
        Integer progress = task.getProgress() == null ? 0 : task.getProgress();
        analysisMapper.update(null, new LambdaUpdateWrapper<ResumeAnalysis>()
                .eq(ResumeAnalysis::getId, task.getId())
                .in(ResumeAnalysis::getStatus, List.of("QUEUED", "ANALYZING"))
                .set(ResumeAnalysis::getStatus, "FAILED")
                .set(ResumeAnalysis::getStage, "FAILED")
                .set(ResumeAnalysis::getProgress, Math.min(progress, 99))
                .set(ResumeAnalysis::getFailureCode, failureCode)
                .set(ResumeAnalysis::getFailureMessage, failureMessage)
                .set(ResumeAnalysis::getLeaseUntil, null)
                .set(ResumeAnalysis::getUpdateTime, LocalDateTime.now()));
    }

    private boolean isRetryable(Exception e) {
        // 永久错误优先：原因链任一 NonTransient 即不可重试
        if (hasNonTransient(e)) {
            return false;
        }
        if (e instanceof java.net.SocketTimeoutException
                || e instanceof java.net.ConnectException
                || e instanceof java.io.IOException) {
            return true;
        }
        if (hasTransientAi(e)) {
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
            if (t instanceof NonTransientAiException) {
                return true;
            }
            // 用 simpleName 精确匹配，避免 NonTransient 被 "TransientAiException" 子串误伤
            if ("NonTransientAiException".equals(t.getClass().getSimpleName())) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    private boolean hasTransientAi(Throwable t) {
        while (t != null) {
            String simple = t.getClass().getSimpleName();
            if ("TransientAiException".equals(simple)) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    private String classifyFailure(Exception e) {
        if (hasNonTransient(e)) {
            return "MODEL_UNAVAILABLE";
        }
        String msg = e.getMessage() == null ? "" : e.getMessage();
        Throwable cause = e.getCause();
        while (cause != null) {
            if (cause.getMessage() != null) {
                msg = msg + " " + cause.getMessage();
            }
            cause = cause.getCause();
        }
        if (msg.contains("超时") || msg.contains("timeout") || msg.contains("Timeout")) {
            return "ANALYSIS_TIMEOUT";
        }
        if (msg.contains("闸门") || msg.contains("不合规") || msg.contains("必须")
                || msg.contains("长度") || msg.contains("dimensions") || msg.contains("issue")
                || msg.contains("headline") || msg.contains("summary") || msg.contains("输出为空")
                || e instanceof IllegalArgumentException) {
            return "INVALID_REPORT";
        }
        return "ANALYSIS_FAILED";
    }

    private String safeMessage(Exception e) {
        String msg = e.getMessage();
        if (msg == null || msg.isBlank()) {
            return "分析失败";
        }
        msg = msg.replaceAll("[A-Za-z]:\\\\[^\\s]+", "[path]")
                .replaceAll("/(?:home|Users|var|tmp|opt)[^\\s]*", "[path]");
        return msg.substring(0, Math.min(500, msg.length()));
    }
}
