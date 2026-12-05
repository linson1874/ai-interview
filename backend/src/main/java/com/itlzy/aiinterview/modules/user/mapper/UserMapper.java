package com.itlzy.aiinterview.modules.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.itlzy.aiinterview.modules.user.entity.User;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface UserMapper extends BaseMapper<User> {
}
