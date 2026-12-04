-- =================================================
-- 11_interview_session_meta.sql —— 合同14：场次岗位快照 + 逐题预设
-- 两代制自宣：t_interview 属存量代（01-04 域），update_time 由
--   ON UPDATE CURRENT_TIMESTAMP 自维护；本脚本新列无时间语义。
-- 不加 interview_mode：AI 语音面试延期，合同字段集不定义该列。
-- 执行顺序：01 → 02 → 03 → 04 → 07 → 08 → 09 → 10 → 11
-- =================================================
ALTER TABLE t_interview
    ADD COLUMN target_role VARCHAR(64) NULL
        COMMENT '本场岗位快照(合同14)；创建时写入，retry不随简历targetJob改名覆盖'
        AFTER resume_id,
    ADD COLUMN round_plan JSON NULL
        COMMENT '逐题预设JSON[{focus,difficulty}]；缺省NULL=不注入预设段；结构校验在应用侧';
