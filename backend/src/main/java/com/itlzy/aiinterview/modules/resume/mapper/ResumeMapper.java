package com.itlzy.aiinterview.modules.resume.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.itlzy.aiinterview.modules.resume.entity.Resume;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface ResumeMapper extends BaseMapper<Resume> {

    @Update("UPDATE t_resume SET cleanup_status=#{status}, update_time=NOW() WHERE id=#{id}")
    int updateCleanupStatus(@Param("id") Long id, @Param("status") String status);

    @Select("SELECT * FROM t_resume WHERE cleanup_status='PENDING' AND deleted=1 AND object_key IS NOT NULL LIMIT #{limit}")
    List<Resume> selectPendingCleanup(@Param("limit") int limit);

    @Select("SELECT * FROM t_resume WHERE cleanup_status='PENDING' AND object_key IS NOT NULL LIMIT #{limit}")
    List<Resume> selectPendingCleanupAll(@Param("limit") int limit);
}