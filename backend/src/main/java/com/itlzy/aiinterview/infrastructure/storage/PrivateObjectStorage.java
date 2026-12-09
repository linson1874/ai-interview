package com.itlzy.aiinterview.infrastructure.storage;

import java.io.InputStream;

/**
 * 私有对象存储服务（S3兼容）
 * 所有操作需经登录+归属校验
 */
public interface PrivateObjectStorage {

    /**
     * 上传文件到私有桶
     * @param objectKey 不可预测的对象键
     * @param contentType MIME类型
     * @param size 文件大小
     * @param input 输入流
     * @throws StorageException 存储不可用
     */
    void putObject(String objectKey, String contentType, long size, InputStream input) throws StorageException;

    /**
     * 下载文件（需归属校验后调用）
     */
    InputStream getObject(String objectKey) throws StorageException;

    /**
     * 删除文件（逻辑删除失败后重试用）
     */
    void deleteObject(String objectKey) throws StorageException;

    /** 对象是否存在；恢复扫描用来判断 UPLOADING 是否已写入存储。 */
    boolean objectExists(String objectKey) throws StorageException;

    class StorageException extends Exception {
        public StorageException(String message) { super(message); }
        public StorageException(String message, Throwable cause) { super(message, cause); }
    }
}
