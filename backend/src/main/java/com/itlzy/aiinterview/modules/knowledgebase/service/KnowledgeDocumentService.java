package com.itlzy.aiinterview.modules.knowledgebase.service;

import com.itlzy.aiinterview.common.PageVO;
import com.itlzy.aiinterview.modules.knowledgebase.vo.KnowledgeDocumentVO;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;

public interface KnowledgeDocumentService {

    KnowledgeDocumentVO upload(Long userId, MultipartFile file, String category) throws Exception;

    PageVO<KnowledgeDocumentVO> page(Long userId, long page, long size, String keyword, String category, String status);

    KnowledgeDocumentVO detail(Long userId, Long id);

    InputStream openFile(Long userId, Long id) throws Exception;

    KnowledgeDocumentVO fileMeta(Long userId, Long id);

    void delete(Long userId, Long id);

    KnowledgeDocumentVO retry(Long userId, Long id);

    /** 供 Ask 链路：本人 READY 资料，否则 404/未就绪 */
    KnowledgeDocumentVO requireReady(Long userId, Long id);

    void recoverStaleUploads();

    void requeueOrphans();

    void retryPendingCleanups();
}
