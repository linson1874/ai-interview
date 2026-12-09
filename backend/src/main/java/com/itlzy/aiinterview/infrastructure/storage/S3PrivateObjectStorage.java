package com.itlzy.aiinterview.infrastructure.storage;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.io.InputStream;
import java.net.URI;

/**
 * S3兼容私有对象存储实现（RustFS/MinIO）
 * 配置从 application.yml 读取 s3.*，密码不进Git
 */
public class S3PrivateObjectStorage implements PrivateObjectStorage {

    private final S3Client s3;
    private final String bucket;

    public S3PrivateObjectStorage(String endpoint, String accessKey, String secretKey, String bucket, String region) {
        this.bucket = bucket;
        this.s3 = S3Client.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(accessKey, secretKey)))
                .forcePathStyle(true) // RustFS/MinIO需要
                .build();
    }

    @Override
    public void putObject(String objectKey, String contentType, long size, InputStream input) throws StorageException {
        try {
            PutObjectRequest req = PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .contentType(contentType)
                    .contentLength(size)
                    .build();
            s3.putObject(req, software.amazon.awssdk.core.sync.RequestBody.fromInputStream(input, size));
        } catch (Exception e) {
            throw new StorageException("STORAGE_UNAVAILABLE: " + e.getMessage(), e);
        }
    }

    @Override
    public InputStream getObject(String objectKey) throws StorageException {
        try {
            GetObjectRequest req = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .build();
            return s3.getObject(req);
        } catch (NoSuchKeyException e) {
            throw new StorageException("OBJECT_NOT_FOUND");
        } catch (Exception e) {
            throw new StorageException("STORAGE_UNAVAILABLE: " + e.getMessage(), e);
        }
    }

    @Override
    public void deleteObject(String objectKey) throws StorageException {
        try {
            DeleteObjectRequest req = DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .build();
            s3.deleteObject(req);
        } catch (Exception e) {
            throw new StorageException("STORAGE_UNAVAILABLE: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean objectExists(String objectKey) throws StorageException {
        try {
            s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(objectKey).build());
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return false;
            }
            throw new StorageException("STORAGE_UNAVAILABLE: " + e.getMessage(), e);
        } catch (Exception e) {
            throw new StorageException("STORAGE_UNAVAILABLE: " + e.getMessage(), e);
        }
    }
}
