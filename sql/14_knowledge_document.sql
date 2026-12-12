-- 合同08增补：个人知识库文档元数据（MySQL）
-- 不存全文；update_time 由 Java 显式写入，禁止 ON UPDATE

CREATE TABLE IF NOT EXISTS t_knowledge_document (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '资料ID',
    user_id         BIGINT       NOT NULL COMMENT '归属用户',
    name            VARCHAR(255) NOT NULL COMMENT '展示名（默认取原文件名）',
    file_name       VARCHAR(255) NOT NULL COMMENT '原始文件名',
    format          VARCHAR(20)  NOT NULL COMMENT '格式：PDF/DOCX/TXT/MD',
    category        VARCHAR(40)  NOT NULL DEFAULT '通用知识' COMMENT '整理分类：岗位题库/公司真题/通用知识/行为面试',
    file_size       BIGINT       NOT NULL COMMENT '文件大小字节',
    object_key      VARCHAR(500) NOT NULL COMMENT '私有对象存储键',
    mime_type       VARCHAR(100) NULL COMMENT '检测后的MIME',
    status          VARCHAR(20)  NOT NULL DEFAULT 'UPLOADING' COMMENT 'UPLOADING/PROCESSING/READY/FAILED/DELETING/DELETED',
    chunk_count     INT          NOT NULL DEFAULT 0 COMMENT '可检索片段数',
    attempt_count   INT          NOT NULL DEFAULT 0 COMMENT '解析尝试次数',
    lease_until     DATETIME     NULL COMMENT '解析租约到期时间，防叠跑',
    failure_code    VARCHAR(50)  NULL COMMENT '失败码',
    failure_message VARCHAR(500) NULL COMMENT '安全失败文案',
    cleanup_status  VARCHAR(20)  NOT NULL DEFAULT 'NONE' COMMENT '清理状态：NONE/PENDING/DONE',
    deleted         INT          NOT NULL DEFAULT 0 COMMENT '逻辑删除',
    create_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '更新时间（Java显式写，禁止ON UPDATE）',
    INDEX idx_kb_doc_user_list (user_id, deleted, create_time, id),
    INDEX idx_kb_doc_user_status (user_id, deleted, status),
    INDEX idx_kb_doc_cleanup (cleanup_status, deleted),
    INDEX idx_kb_doc_processing_lease (status, lease_until, update_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='个人知识库资料元数据';
