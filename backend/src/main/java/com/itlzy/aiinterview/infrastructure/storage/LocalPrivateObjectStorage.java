package com.itlzy.aiinterview.infrastructure.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** 合同12 本地联调：用目录模拟私有对象存储，不依赖 MinIO/RustFS。 */
public class LocalPrivateObjectStorage implements PrivateObjectStorage {

    private final Path root;

    public LocalPrivateObjectStorage(Path root) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        Files.createDirectories(this.root);
    }

    @Override
    public void putObject(String objectKey, String contentType, long size, InputStream input) throws StorageException {
        try {
            Path target = resolve(objectKey);
            Files.createDirectories(target.getParent());
            Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new StorageException("STORAGE_UNAVAILABLE: " + e.getMessage(), e);
        }
    }

    @Override
    public InputStream getObject(String objectKey) throws StorageException {
        try {
            Path target = resolve(objectKey);
            if (!Files.exists(target)) {
                throw new StorageException("OBJECT_NOT_FOUND");
            }
            return Files.newInputStream(target);
        } catch (StorageException e) {
            throw e;
        } catch (Exception e) {
            throw new StorageException("STORAGE_UNAVAILABLE: " + e.getMessage(), e);
        }
    }

    @Override
    public void deleteObject(String objectKey) throws StorageException {
        try {
            Path target = resolve(objectKey);
            Files.deleteIfExists(target);
        } catch (Exception e) {
            throw new StorageException("STORAGE_UNAVAILABLE: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean objectExists(String objectKey) throws StorageException {
        try {
            return Files.exists(resolve(objectKey));
        } catch (StorageException e) {
            throw e;
        } catch (Exception e) {
            throw new StorageException("STORAGE_UNAVAILABLE: " + e.getMessage(), e);
        }
    }

    private Path resolve(String objectKey) throws StorageException {
        if (objectKey == null || objectKey.isBlank()) {
            throw new StorageException("OBJECT_KEY_INVALID");
        }
        Path resolved = root.resolve(objectKey).normalize();
        if (!resolved.startsWith(root)) {
            throw new StorageException("OBJECT_KEY_INVALID");
        }
        return resolved;
    }
}
