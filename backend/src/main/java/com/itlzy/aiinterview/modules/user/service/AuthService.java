package com.itlzy.aiinterview.modules.user.service;

import com.itlzy.aiinterview.modules.user.dto.LoginDTO;
import com.itlzy.aiinterview.modules.user.vo.LoginVO;
import com.itlzy.aiinterview.modules.user.vo.UserVO;

/** 登录认证接口。
 *  @author 林子阳 */
public interface AuthService {
    LoginVO login(LoginDTO dto);

    UserVO me(Long userId);
    void logout(Long userId);
}
