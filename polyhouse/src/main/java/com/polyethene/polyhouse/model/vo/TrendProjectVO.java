package com.polyethene.polyhouse.model.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 当期基础资料快照；不包含 README 正文、上游错误或内部令牌。
 * @param rankNum 来源榜单排名，筛选后也不重排为新的官方排名
 * @param repositoryId GitHub 编号以字符串传输；仓库身份无法确认时为 null
 * @param fullName 当时的仓库全名
 * @param repoUrl 由已校验全名生成的 GitHub HTTPS 链接
 * @param description 当时的公开项目描述
 * @param primaryLanguage 主语言，未知为 null
 * @param totalStars 采集到的总 Star，未知为 null 而非零
 * @param starsAdded 来源标注的本周期新增 Star，未知为 null
 * @param forksCount Fork 数，未知为 null
 * @param license 识别的 SPDX 许可证，未识别为 null，不表示允许商用
 * @param archived GitHub 是否已归档，资料未知为 null
 * @param repoType CODE_PROJECT、DOC_LIST 或 UNKNOWN，不以无语言直接判文档
 * @param classificationReason 分类依据的稳定代号，避免把猜测说成事实
 * @param metadataStatus AVAILABLE 或 UNAVAILABLE，说明元数据是否完整补全
 * @param readmeStatus AVAILABLE、MISSING 或 UNAVAILABLE，区分不存在与获取失败
 * @param insightStatus 区分 ANALYZED、REUSED、STALE 及缺失原因，不伪造 AI 已完成
 * @param insight 当前选用的解读，缺失为 null；旧日报未有此字段也可读取
 * @param insightReason 本次未出新稿的公开原因；历史未记录或已成功时为空
 * @param presence 当期相对前 7 日已发布快照实时计算的榜上异动信号；归档存储或无前序历史时为 null
 * @param risingStar 基于单一权威规则 TrendRisingStarRule 实时判定的早期潜力仓标记；归档原件不落库，公开查询时附加
 */
public record TrendProjectVO(int rankNum, String repositoryId, String fullName, String repoUrl,
                             String description, String primaryLanguage, Long totalStars, Long starsAdded,
                             Long forksCount, String license, Boolean archived, String repoType,
                             String classificationReason, String metadataStatus, String readmeStatus,
                             String insightStatus, TrendInsightVO insight,
                             @JsonInclude(JsonInclude.Include.NON_NULL) String insightReason,
                             @JsonInclude(JsonInclude.Include.NON_NULL) TrendPresenceVO presence,
                             @JsonInclude(JsonInclude.Include.NON_NULL) Boolean risingStar) {
    /** 兼容 19 参既有投影，公开查询实时计算潜力仓标记时不修改不可变归档快照。 */
    public TrendProjectVO(int rankNum, String repositoryId, String fullName, String repoUrl,
                          String description, String primaryLanguage, Long totalStars, Long starsAdded,
                          Long forksCount, String license, Boolean archived, String repoType,
                          String classificationReason, String metadataStatus, String readmeStatus,
                          String insightStatus, TrendInsightVO insight, String insightReason, TrendPresenceVO presence) {
        this(rankNum, repositoryId, fullName, repoUrl, description, primaryLanguage, totalStars, starsAdded, forksCount,
                license, archived, repoType, classificationReason, metadataStatus, readmeStatus, insightStatus, insight,
                insightReason, presence, null);
    }
    /** 保留既有归档与测试投影，动态异动信号由查询层实时计算而不写入归档 JSON。 */
    public TrendProjectVO(int rankNum, String repositoryId, String fullName, String repoUrl,
                          String description, String primaryLanguage, Long totalStars, Long starsAdded,
                          Long forksCount, String license, Boolean archived, String repoType,
                          String classificationReason, String metadataStatus, String readmeStatus,
                          String insightStatus, TrendInsightVO insight, String insightReason) {
        this(rankNum, repositoryId, fullName, repoUrl, description, primaryLanguage, totalStars, starsAdded, forksCount,
                license, archived, repoType, classificationReason, metadataStatus, readmeStatus, insightStatus, insight,
                insightReason, null, null);
    }
    /** 保留既有采集与测试投影，缺失的原因不从历史状态倒推。 */
    public TrendProjectVO(int rankNum, String repositoryId, String fullName, String repoUrl,
                          String description, String primaryLanguage, Long totalStars, Long starsAdded,
                          Long forksCount, String license, Boolean archived, String repoType,
                          String classificationReason, String metadataStatus, String readmeStatus, String insightStatus, TrendInsightVO insight) {
        this(rankNum, repositoryId, fullName, repoUrl, description, primaryLanguage, totalStars, starsAdded, forksCount,
                license, archived, repoType, classificationReason, metadataStatus, readmeStatus, insightStatus, insight,
                null, null, null);
    }
    /** 基础采集仍不依赖 AI，兼容既有内部投影及历史 JSON 缺失解读字段。 */
    public TrendProjectVO(int rankNum, String repositoryId, String fullName, String repoUrl,
                           String description, String primaryLanguage, Long totalStars, Long starsAdded,
                           Long forksCount, String license, Boolean archived, String repoType,
                           String classificationReason, String metadataStatus, String readmeStatus, String insightStatus) {
        this(rankNum, repositoryId, fullName, repoUrl, description, primaryLanguage, totalStars, starsAdded,
                forksCount, license, archived, repoType, classificationReason, metadataStatus, readmeStatus,
                insightStatus, null, null, null, null);
    }

    /** 更新仓库标识时保留榜单资料及完整度，避免把身份线索当成已补齐资料。 */
    public TrendProjectVO withRepositoryId(String id) {
        return new TrendProjectVO(rankNum, id, fullName, repoUrl, description, primaryLanguage,
                totalStars, starsAdded, forksCount, license, archived, repoType, classificationReason,
                metadataStatus, readmeStatus, insightStatus, insight, insightReason, presence, risingStar);
    }

    /** 只替换解读投影，保留本次榜单的基础资料，不回写其他日报。 */
    public TrendProjectVO withInsight(String status, TrendInsightVO value) {
        return withInsight(status, value, null);
    }

    /** 旧稿来源与本次分析结果独立归档，保留被拒稿或预算不足等事实。 */
    public TrendProjectVO withInsight(String status, TrendInsightVO value, String reason) {
        return new TrendProjectVO(rankNum, repositoryId, fullName, repoUrl, description, primaryLanguage,
                totalStars, starsAdded, forksCount, license, archived, repoType, classificationReason,
                metadataStatus, readmeStatus, status, value, reason, presence, risingStar);
    }

    /** 仅在公开查询返回视图上附加当期异动身份，不修改不可变归档快照。 */
    public TrendProjectVO withPresence(TrendPresenceVO value) {
        return new TrendProjectVO(rankNum, repositoryId, fullName, repoUrl, description, primaryLanguage,
                totalStars, starsAdded, forksCount, license, archived, repoType, classificationReason,
                metadataStatus, readmeStatus, insightStatus, insight, insightReason, value, risingStar);
    }

    /** 仅在公开查询返回视图上附加早期潜力仓判定标记，不修改不可变归档快照。 */
    public TrendProjectVO withRisingStar(Boolean value) {
        return new TrendProjectVO(rankNum, repositoryId, fullName, repoUrl, description, primaryLanguage,
                totalStars, starsAdded, forksCount, license, archived, repoType, classificationReason,
                metadataStatus, readmeStatus, insightStatus, insight, insightReason, presence, value);
    }
}
