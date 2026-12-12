package com.itlzy.aiinterview.modules.knowledgebase.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class AskDTO {

    @NotBlank(message = "问题不能为空")
    @Size(max = 500,message = "问题不能超过500字")
    private String question;

    /** 个人资料模式：本人 READY 资料 ID；缺省走共享题库 */
    private Long knowledgeBaseId;
}
