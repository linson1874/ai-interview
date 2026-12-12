package com.itlzy.aiinterview.modules.knowledgebase.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.itlzy.aiinterview.modules.knowledgebase.entity.KnowledgeDocument;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface KnowledgeDocumentMapper extends BaseMapper<KnowledgeDocument> {

    @Select("SELECT * FROM t_knowledge_document WHERE cleanup_status='PENDING' AND deleted=1 AND object_key IS NOT NULL LIMIT #{limit}")
    List<KnowledgeDocument> selectPendingCleanup(@Param("limit") int limit);

    @org.apache.ibatis.annotations.Update("UPDATE t_knowledge_document SET cleanup_status=#{status}, status=#{docStatus}, deleted=1, update_time=NOW() WHERE id=#{id}")
    int updateCleanupDone(@Param("id") Long id, @Param("status") String status, @Param("docStatus") String docStatus);
}
