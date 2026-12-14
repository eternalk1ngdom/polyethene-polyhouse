package com.polyethene.polyhouse.model.vo;

/**
 * 屋主手动触发官方周榜或月榜采编后的回执视图（禁缓存）。
 *
 * @param outcome 执行结果：PUBLISHED（本次新发布）、ALREADY_EXISTS（当期已存在，零费用幂等返回）或 UNAVAILABLE（未迁移/关闭）
 * @param message 面向屋主的简明中文说明
 * @param summary 对应当期榜单摘要，失败或未迁移时为 null
 */
public record TrendPeriodBoardSyncVO(String outcome,
                                     String message,
                                     TrendPeriodBoardSummaryVO summary) {
    /** 本次新完成采编并发布入库。 */
    public static final String OUTCOME_PUBLISHED = "PUBLISHED";
    /** 当期快照已存在，同周期幂等跳过外部请求。 */
    public static final String OUTCOME_ALREADY_EXISTS = "ALREADY_EXISTS";
    /** 模块关闭或 006 表尚未迁移。 */
    public static final String OUTCOME_UNAVAILABLE = "UNAVAILABLE";
}
