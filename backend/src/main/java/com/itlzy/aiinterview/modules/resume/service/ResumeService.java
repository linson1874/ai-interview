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
}
