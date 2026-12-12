package com.itlzy.aiinterview.modules.knowledgebase.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("t_knowledge_document")
public class KnowledgeDocument {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String name;

    private String fileName;

    private String format;

    private String category;

    private Long fileSize;

    private String objectKey;

    private String mimeType;

    /** UPLOADING / PROCESSING / READY / FAILED / DELETING / DELETED */
    private String status;

    private Integer chunkCount;

    private Integer attemptCount;

    /** 解析租约到期时间；未过期时禁止叠跑 */
    private LocalDateTime leaseUntil;

    private String failureCode;

    private String failureMessage;

    /** NONE / PENDING / DONE */
    private String cleanupStatus;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
