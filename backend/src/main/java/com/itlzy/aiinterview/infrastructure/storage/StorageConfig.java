package com.itlzy.aiinterview.infrastructure.storage;

import com.itlzy.aiinterview.infrastructure.file.PdfBoxExtractor;
import com.itlzy.aiinterview.infrastructure.file.ResumeDocumentExtractor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

/** 合同12：文档提取器与私有对象存储 Bean。 */
@Configuration
public class StorageConfig {

    @Bean
    public ResumeDocumentExtractor resumeDocumentExtractor(
            @Value("${resume.document.max-pages:5}") int maxPages,
            @Value("${resume.document.min-chars:100}") int minChars) {
        return new PdfBoxExtractor(maxPages, minChars);
    }

    @Bean
    public PrivateObjectStorage privateObjectStorage(
            @Value("${storage.type:s3}") String storageType,
            @Value("${storage.local-root:./data/private-objects}") String localRoot,
            @Value("${s3.endpoint:}") String endpoint,
            @Value("${s3.access-key:}") String accessKey,
            @Value("${s3.secret-key:}") String secretKey,
            @Value("${s3.bucket:}") String bucket,
            @Value("${s3.region:us-east-1}") String region) throws Exception {
        if ("local".equalsIgnoreCase(storageType)) {
            return new LocalPrivateObjectStorage(Path.of(localRoot));
        }
        return new S3PrivateObjectStorage(endpoint, accessKey, secretKey, bucket, region);
    }
}
