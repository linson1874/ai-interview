package com.itlzy.aiinterview.modules.review;

/** 复习域工程常量（合同09，InterviewStream 同层同级）：Redis 键名与状态枚举值是工程结构件不是旋钮。
 *  @author 林子阳 */
public final class ReviewKeys {

    private ReviewKeys() {
    }

    /** 到期队列 ZSET 键（member=复习项 id，score=下次到期时间戳），重启可重建 */
    public static final String QUEUE_KEY = "review:queue";

    /** t_review_item.status 两值（F2① CAS 状态机；processing 带租约防死锁） */
    public static final String STATUS_DUE = "due";
    public static final String STATUS_PROCESSING = "processing";

    /** t_skill_profile.axis 两值（E1 两轴不串门的表结构形态） */
    public static final String AXIS_TAG = "tag";
    public static final String AXIS_CATEGORY = "category";

    /** t_review_log.result 三档（B 裁决：>=4 前进 / <=2 回盒一 / =3 冻结） */
    public static final String RESULT_PROMOTE = "promote";
    public static final String RESULT_DEMOTE = "demote";
    public static final String RESULT_FREEZE = "freeze";
}
