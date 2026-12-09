package com.itlzy.aiinterview.modules.resume.service;

import com.itlzy.aiinterview.modules.resume.vo.ResumeDetailVO;

public class ResumeUploadResult {
    public final Long resumeId;
    public final String sourceType;
    public final String documentFormat;
    public final String uploadStatus;
    public final String originalFilename;
    public final Long fileSize;
    public final Integer pageCount;
    public final String createTime;

    public ResumeUploadResult(Long resumeId, String sourceType, String documentFormat, String uploadStatus,
                              String originalFilename, Long fileSize, Integer pageCount, String createTime) {
        this.resumeId = resumeId;
        this.sourceType = sourceType;
        this.documentFormat = documentFormat;
        this.uploadStatus = uploadStatus;
        this.originalFilename = originalFilename;
        this.fileSize = fileSize;
        this.pageCount = pageCount;
        this.createTime = createTime;
    }
}
