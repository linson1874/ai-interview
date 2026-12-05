package com.itlzy.aiinterview.modules.interview.vo;

import com.itlzy.aiinterview.modules.ai.vo.UsageVO;

import lombok.Data;

/** 追问回执（合同10 A/E）。source 不进候选人话术但进响应体供前端审计展示（C 标注裁决的"API 不标"指不做降级提示文案，字段本身是数据） */
@Data
public class FollowupVO {

    /** 追问行 id——候选人拿它走 PUT /answer/{qid}（A 定稿：答追问复用现行端点） */
    private Long questionId;

    private String question;

    /** 追问策略中文字面 */
    private String strategy;

    /** 来源：kb 题池命中 / llm 现编 */
    private String source;

    /** 第几层追问（1 或 2），派生值不落库 */
    private Integer depth;

    /** llm 路径才有收据；kb 路径 null（没烧 chat 的钱，诚实回显） */
    private UsageVO usage;
}
