package com.itlzy.aiinterview.modules.resume.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("t_resume")
public class Resume {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String realName;

    private String targetJob;

    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String education;

    private String skills;

    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String selfIntro;

    /** 合同12：LEGACY=结构化旧档案，DOCUMENT=上传文档 */
    private String sourceType;

    private String documentFormat;

    private String originalFilename;

    private String objectKey;

    private String mimeType;

    private String fileSha256;

    private Long fileSize;

    private Integer pageCount;

    /** UPLOADING/READY/FAILED */
    private String uploadStatus;

    /** NONE/PENDING/DONE */
    private String cleanupStatus;

    private String extractedText;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}
