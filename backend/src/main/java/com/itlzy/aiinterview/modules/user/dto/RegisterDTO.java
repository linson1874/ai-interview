package com.itlzy.aiinterview.modules.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class RegisterDTO {

    @NotBlank(message = "用户名不能为空")
    @Size(min = 3,max = 32,message = "用户名长度为3-32")
    private String username;

    @NotBlank(message = "密码不能为空")
    @Size(min = 6, max = 32, message = "密码至少6位")
    private String password;

    @Size(max = 32)
    private String nickname;
}
