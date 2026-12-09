package com.itlzy.aiinterview.modules.resume.service;

import com.itlzy.aiinterview.modules.resume.dto.ResumeSaveDTO;
import com.itlzy.aiinterview.common.PageVO;
import com.itlzy.aiinterview.modules.resume.vo.ResumeDetailVO;
import com.itlzy.aiinterview.modules.resume.vo.ResumeListItemVO;

/** 简历业务接口。
 *  @author 林子阳 */
public interface ResumeService {

    void create(Long userId, ResumeSaveDTO dto);

    void update(Long userId,Long id,ResumeSaveDTO dto);

    void delete(Long userId,Long id);

    PageVO<ResumeListItemVO> page(Long userId, long page, long size);

    ResumeDetailVO detail(Long userId, Long id);

    /** 合同12：上传PDF文档简历 */
    ResumeUploadResult uploadDocument(Long userId, java.io.InputStream input, String originalFilename, long fileSize) throws Exception;

    /** 合同12：获取原文件（私有存储） */
    java.io.InputStream getDocumentFile(Long userId, Long resumeId) throws Exception;

    /** 合同12：出题用清洗全文；LEGACY 返回 null。不进详情 VO。 */
    String documentTextForInterview(Long userId, Long resumeId);

    void recoverStaleUploads();

    void retryPendingCleanups();

    /** 合同12 复审：清理所有 PENDING（含 deleted=0 的 FAILED 记录） */
    void retryAllPendingCleanups();
}
