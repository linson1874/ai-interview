-- 合同15：顺序作答与自动追问
-- 表：t_interview 新增 answer_flow_version 列
-- 既有行保持 NULL；新建场次服务端写入 1；客户端不得传此字段

ALTER TABLE t_interview
    ADD COLUMN answer_flow_version TINYINT NULL
        COMMENT 'null=旧流程；1=顺序作答+自动追问（合同15）';

-- 说明：
-- 1. 不新增索引/约束
-- 2. 当前节点由题目答案 + 分数 + 父子关系 + 预算派生
-- 3. 既有场次（NULL）继续使用合同14流程
