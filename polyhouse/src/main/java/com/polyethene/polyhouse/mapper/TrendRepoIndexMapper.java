package com.polyethene.polyhouse.mapper;

import com.polyethene.polyhouse.model.entity.TrendCatalogFacetCount;
import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import org.apache.ibatis.annotations.*;

import java.time.LocalDate;
import java.util.List;

/**
 * 星潮 005 派生索引双表持久层（去重目录表 + 逐期上榜流水表）。
 * 两表均为不可变日报原件的纯派生只读视图；旧库未执行 005 迁移时由上层服务捕获异常优雅降级。
 */
@Mapper
public interface TrendRepoIndexMapper {
    /** 幂等写入或更新单条去重项目目录汇总行。 */
    @Insert("""
        INSERT INTO tool_trend_repo_catalog (
            repo_key, repository_id, full_name, repo_url,
            first_period_date, latest_period_date, effective_days,
            best_rank, latest_rank, latest_total_stars, peak_stars_added, latest_stars_added,
            primary_language, latest_category, has_insight, is_rising_star,
            latest_definition, description, updated_at
        ) VALUES (
            #{repoKey}, #{repositoryId}, #{fullName}, #{repoUrl},
            #{firstPeriodDate}, #{latestPeriodDate}, #{effectiveDays},
            #{bestRank}, #{latestRank}, #{latestTotalStars}, #{peakStarsAdded}, #{latestStarsAdded},
            #{primaryLanguage}, #{latestCategory}, #{hasInsight}, #{isRisingStar},
            #{latestDefinition}, #{description}, #{updatedAt}
        )
        ON DUPLICATE KEY UPDATE
            repository_id = #{repositoryId},
            full_name = #{fullName},
            repo_url = #{repoUrl},
            first_period_date = #{firstPeriodDate},
            latest_period_date = #{latestPeriodDate},
            effective_days = #{effectiveDays},
            best_rank = #{bestRank},
            latest_rank = #{latestRank},
            latest_total_stars = #{latestTotalStars},
            peak_stars_added = #{peakStarsAdded},
            latest_stars_added = #{latestStarsAdded},
            primary_language = #{primaryLanguage},
            latest_category = #{latestCategory},
            has_insight = #{hasInsight},
            is_rising_star = #{isRisingStar},
            latest_definition = #{latestDefinition},
            description = #{description},
            updated_at = #{updatedAt}
        """)
    int upsertCatalog(TrendRepoCatalogRecord record);

    /** 幂等写入或更新单条逐期上榜流水行。 */
    @Insert("""
        INSERT INTO tool_trend_repo_appearance (
            repo_key, period_date, full_name, rank_num,
            total_stars, stars_added, primary_language, category,
            insight_status, board_status, duplicate_of_date, is_rising_star
        ) VALUES (
            #{repoKey}, #{periodDate}, #{fullName}, #{rankNum},
            #{totalStars}, #{starsAdded}, #{primaryLanguage}, #{category},
            #{insightStatus}, #{boardStatus}, #{duplicateOfDate}, #{isRisingStar}
        )
        ON DUPLICATE KEY UPDATE
            full_name = #{fullName},
            rank_num = #{rankNum},
            total_stars = #{totalStars},
            stars_added = #{starsAdded},
            primary_language = #{primaryLanguage},
            category = #{category},
            insight_status = #{insightStatus},
            board_status = #{boardStatus},
            duplicate_of_date = #{duplicateOfDate},
            is_rising_star = #{isRisingStar}
        """)
    int upsertAppearance(TrendRepoAppearanceRecord record);

    /** 按期号查询已写入的 repo_key 集合，用于同日重发时清理新版本中已移除的旧条目。 */
    @Select("SELECT repo_key FROM tool_trend_repo_appearance WHERE period_date = #{day}")
    @Options(timeout = 3)
    List<String> findAppearanceKeysByDate(@Param("day") LocalDate day);

    /** 删除指定期号的旧流水，供同日重发最新日报版本时原子替换。 */
    @Delete("DELETE FROM tool_trend_repo_appearance WHERE period_date = #{day}")
    int deleteAppearancesByDate(@Param("day") LocalDate day);

    /** 删除不再拥有任何上榜流水的孤儿目录行。 */
    @Delete("DELETE FROM tool_trend_repo_catalog WHERE repo_key = #{repoKey}")
    int deleteCatalog(@Param("repoKey") String repoKey);

    /** 按规范主键读取单条目录记录，用于增量发布时继承既有文本摘要与元数据。 */
    @Select("""
        SELECT repo_key, repository_id, full_name, repo_url,
               first_period_date, latest_period_date, effective_days,
               best_rank, latest_rank, latest_total_stars, peak_stars_added, latest_stars_added,
               primary_language, latest_category, has_insight, is_rising_star,
               latest_definition, description, updated_at
        FROM tool_trend_repo_catalog
        WHERE repo_key = #{repoKey}
        """)
    @Options(timeout = 3)
    TrendRepoCatalogRecord findCatalog(@Param("repoKey") String repoKey);

    /** 按规范主键升序读取单仓库全量历史流水，用于重算汇总字段与后续历史轨迹查询。 */
    @Select("""
        SELECT repo_key, period_date, full_name, rank_num,
               total_stars, stars_added, primary_language, category,
               insight_status, board_status, duplicate_of_date, is_rising_star
        FROM tool_trend_repo_appearance
        WHERE repo_key = #{repoKey}
        ORDER BY period_date ASC
        """)
    @Options(timeout = 3)
    List<TrendRepoAppearanceRecord> findAppearancesByRepoKey(@Param("repoKey") String repoKey);

    /** 读取指定日期早于 day 的最近一期榜单流水头部（仅需 1 行），用于快速判断连续冻榜的首发更新日。 */
    @Select("""
        SELECT repo_key, period_date, full_name, rank_num,
               total_stars, stars_added, primary_language, category,
               insight_status, board_status, duplicate_of_date, is_rising_star
        FROM tool_trend_repo_appearance
        WHERE period_date = #{day}
        ORDER BY rank_num ASC
        LIMIT 1
        """)
    @Options(timeout = 3)
    TrendRepoAppearanceRecord findFirstAppearanceByDate(@Param("day") LocalDate day);

    /** 按仓库全名查找最近更新的一条目录记录（走 idx_catalog_fullname 索引，兼容未传 repositoryId 的轨迹查询）。 */
    @Select("""
        SELECT repo_key, repository_id, full_name, repo_url,
               first_period_date, latest_period_date, effective_days,
               best_rank, latest_rank, latest_total_stars, peak_stars_added, latest_stars_added,
               primary_language, latest_category, has_insight, is_rising_star,
               latest_definition, description, updated_at
        FROM tool_trend_repo_catalog
        WHERE full_name = #{fullName}
        ORDER BY latest_period_date DESC
        LIMIT 1
        """)
    @Options(timeout = 3)
    TrendRepoCatalogRecord findLatestCatalogByFullName(@Param("fullName") String fullName);

    /** 按历史曾用仓库全名在流水表反查归并后的稳定 repo_key（走 idx_appearance_fullname 索引，兼容改名仓库老期详情）。 */
    @Select("""
        SELECT repo_key
        FROM tool_trend_repo_appearance
        WHERE full_name = #{fullName}
        ORDER BY period_date DESC
        LIMIT 1
        """)
    @Options(timeout = 3)
    String findLatestRepoKeyByAppearanceFullName(@Param("fullName") String fullName);

    /** 统计全站去重项目目录总容量（无过滤条件）。 */
    @Select("SELECT COUNT(*) FROM tool_trend_repo_catalog")
    @Options(timeout = 3)
    long countCatalogTotal();

    /** 查询资料库最新收录的有效上榜日期。 */
    @Select("SELECT MAX(latest_period_date) FROM tool_trend_repo_catalog")
    @Options(timeout = 3)
    LocalDate findCatalogLatestDate();

    /** 聚合全站非空编程语言分布（按项目数降序、语言名升序，最多返回前 60 种）。 */
    @Select("""
        SELECT primary_language AS name, COUNT(*) AS count
        FROM tool_trend_repo_catalog
        WHERE primary_language IS NOT NULL AND primary_language <> ''
        GROUP BY primary_language
        ORDER BY count DESC, name ASC
        LIMIT 60
        """)
    @Options(timeout = 3)
    List<TrendCatalogFacetCount> findCatalogLanguageCounts();

    /** 聚合全站已分类技术赛道分布（按项目数降序）。 */
    @Select("""
        SELECT latest_category AS name, COUNT(*) AS count
        FROM tool_trend_repo_catalog
        WHERE latest_category IS NOT NULL AND latest_category <> ''
        GROUP BY latest_category
        ORDER BY count DESC, name ASC
        """)
    @Options(timeout = 3)
    List<TrendCatalogFacetCount> findCatalogCategoryCounts();

    /** 统计当前资料库检索与筛选条件命中的项目总数（全部参数绑定且显式转义 LIKE 通配符）。 */
    @Select("""
        <script>
        SELECT COUNT(*)
        FROM tool_trend_repo_catalog
        <where>
            <if test="qPattern != null">
                AND (
                    full_name LIKE #{qPattern} ESCAPE '\\\\'
                    OR latest_definition LIKE #{qPattern} ESCAPE '\\\\'
                    OR description LIKE #{qPattern} ESCAPE '\\\\'
                )
            </if>
            <if test="cat != null">AND latest_category = #{cat}</if>
            <if test="lang != null">AND primary_language = #{lang}</if>
            <if test="risingOnly">AND is_rising_star = 1</if>
        </where>
        </script>
        """)
    @Options(timeout = 3)
    long countCatalogSearch(@Param("qPattern") String qPattern,
                            @Param("cat") String cat,
                            @Param("lang") String lang,
                            @Param("risingOnly") boolean risingOnly);

    /**
     * 分页检索全站去重开源项目目录；动态排序严格由服务端白名单 choose 静态分支选择，绝不拼接原始排序字符串。
     */
    @Select("""
        <script>
        SELECT repo_key, repository_id, full_name, repo_url,
               first_period_date, latest_period_date, effective_days,
               best_rank, latest_rank, latest_total_stars, peak_stars_added, latest_stars_added,
               primary_language, latest_category, has_insight, is_rising_star,
               latest_definition, description, updated_at
        FROM tool_trend_repo_catalog
        <where>
            <if test="qPattern != null">
                AND (
                    full_name LIKE #{qPattern} ESCAPE '\\\\'
                    OR latest_definition LIKE #{qPattern} ESCAPE '\\\\'
                    OR description LIKE #{qPattern} ESCAPE '\\\\'
                )
            </if>
            <if test="cat != null">AND latest_category = #{cat}</if>
            <if test="lang != null">AND primary_language = #{lang}</if>
            <if test="risingOnly">AND is_rising_star = 1</if>
        </where>
        <choose>
            <when test="sort == 'days'">
                ORDER BY effective_days DESC, latest_period_date DESC, best_rank ASC
            </when>
            <when test="sort == 'peak_stars'">
                ORDER BY (peak_stars_added IS NULL) ASC, peak_stars_added DESC, latest_period_date DESC, best_rank ASC
            </when>
            <when test="sort == 'total_stars'">
                ORDER BY (latest_total_stars IS NULL) ASC, latest_total_stars DESC, latest_period_date DESC, best_rank ASC
            </when>
            <otherwise>
                ORDER BY latest_period_date DESC, best_rank ASC, effective_days DESC
            </otherwise>
        </choose>
        LIMIT #{limit} OFFSET #{offset}
        </script>
        """)
    @Options(timeout = 3)
    List<TrendRepoCatalogRecord> searchCatalog(@Param("qPattern") String qPattern,
                                               @Param("cat") String cat,
                                               @Param("lang") String lang,
                                               @Param("risingOnly") boolean risingOnly,
                                               @Param("sort") String sort,
                                               @Param("limit") int limit,
                                               @Param("offset") int offset);

    /**
     * 按自然日闭区间查询 005 逐期上榜流水（走 idx_appearance_date 索引），支撑 30 日多周期风向轻聚合免读大 JSON。
     */
    @Select("""
        SELECT repo_key, period_date, full_name, rank_num,
               total_stars, stars_added, primary_language, category,
               insight_status, board_status, duplicate_of_date, is_rising_star
        FROM tool_trend_repo_appearance
        WHERE period_date BETWEEN #{startDate} AND #{endDate}
        ORDER BY period_date DESC, rank_num ASC
        """)
    @Options(timeout = 5)
    List<TrendRepoAppearanceRecord> findAppearancesInDateRange(@Param("startDate") LocalDate startDate,
                                                               @Param("endDate") LocalDate endDate);

    /**
     * 按规范主键批量读取去重目录元数据（repoUrl / repositoryId / latestDefinition），供 30 日聚合补齐展示字段。
     */
    @Select("""
        <script>
        SELECT repo_key, repository_id, full_name, repo_url,
               first_period_date, latest_period_date, effective_days,
               best_rank, latest_rank, latest_total_stars, peak_stars_added, latest_stars_added,
               primary_language, latest_category, has_insight, is_rising_star,
               latest_definition, description, updated_at
        FROM tool_trend_repo_catalog
        WHERE repo_key IN
        <foreach collection="repoKeys" item="key" open="(" separator="," close=")">
            #{key}
        </foreach>
        </script>
        """)
    @Options(timeout = 5)
    List<TrendRepoCatalogRecord> findCatalogByRepoKeys(@Param("repoKeys") List<String> repoKeys);

    /**
     * 按仓库全名批量读取去重目录元数据，供官方周/月榜反查稳定编号与标记是否曾在站内日榜出现。
     */
    @Select("""
        <script>
        SELECT repo_key, repository_id, full_name, repo_url,
               first_period_date, latest_period_date, effective_days,
               best_rank, latest_rank, latest_total_stars, peak_stars_added, latest_stars_added,
               primary_language, latest_category, has_insight, is_rising_star,
               latest_definition, description, updated_at
        FROM tool_trend_repo_catalog
        WHERE full_name IN
        <foreach collection="fullNames" item="name" open="(" separator="," close=")">
            #{name}
        </foreach>
        </script>
        """)
    @Options(timeout = 5)
    List<TrendRepoCatalogRecord> findCatalogByFullNames(@Param("fullNames") List<String> fullNames);

    /**
     * 倒序查询 005 流水表中拥有至少一个有效更新日（UPDATED）的自然年份列表，供年度风向年份切换器使用。
     */
    @Select("""
        SELECT DISTINCT YEAR(period_date) AS year_num
        FROM tool_trend_repo_appearance
        WHERE board_status = 'UPDATED'
        ORDER BY year_num DESC
        """)
    @Options(timeout = 3)
    List<Integer> findAvailableYears();

    /** 分批只读遍历全站去重项目目录，供内容治理一键存量扫描（0 元规则扫描）使用。 */
    @Select("""
        SELECT repo_key, repository_id, full_name, repo_url,
               first_period_date, latest_period_date, effective_days,
               best_rank, latest_rank, latest_total_stars, peak_stars_added, latest_stars_added,
               primary_language, latest_category, has_insight, is_rising_star,
               latest_definition, description, updated_at
        FROM tool_trend_repo_catalog
        ORDER BY repo_key ASC
        LIMIT #{limit} OFFSET #{offset}
        """)
    @Options(timeout = 5)
    List<TrendRepoCatalogRecord> findCatalogBatch(@Param("limit") int limit, @Param("offset") int offset);

    /** 排除已屏蔽仓库后统计全站去重项目目录总容量。 */
    @Select("""
        <script>
        SELECT COUNT(*)
        FROM tool_trend_repo_catalog
        <where>
            <if test="blockedKeys != null and blockedKeys.size() > 0">
                AND repo_key NOT IN
                <foreach collection="blockedKeys" item="k" open="(" separator="," close=")">#{k}</foreach>
            </if>
            <if test="blockedNames != null and blockedNames.size() > 0">
                AND LOWER(full_name) NOT IN
                <foreach collection="blockedNames" item="n" open="(" separator="," close=")">#{n}</foreach>
            </if>
        </where>
        </script>
        """)
    @Options(timeout = 3)
    long countCatalogTotalExcluding(@Param("blockedKeys") List<String> blockedKeys,
                                    @Param("blockedNames") List<String> blockedNames);

    /** 排除已屏蔽仓库后查询资料库最新收录日期。 */
    @Select("""
        <script>
        SELECT MAX(latest_period_date)
        FROM tool_trend_repo_catalog
        <where>
            <if test="blockedKeys != null and blockedKeys.size() > 0">
                AND repo_key NOT IN
                <foreach collection="blockedKeys" item="k" open="(" separator="," close=")">#{k}</foreach>
            </if>
            <if test="blockedNames != null and blockedNames.size() > 0">
                AND LOWER(full_name) NOT IN
                <foreach collection="blockedNames" item="n" open="(" separator="," close=")">#{n}</foreach>
            </if>
        </where>
        </script>
        """)
    @Options(timeout = 3)
    LocalDate findCatalogLatestDateExcluding(@Param("blockedKeys") List<String> blockedKeys,
                                             @Param("blockedNames") List<String> blockedNames);

    /** 排除已屏蔽仓库后聚合编程语言分布。 */
    @Select("""
        <script>
        SELECT primary_language AS name, COUNT(*) AS count
        FROM tool_trend_repo_catalog
        <where>
            primary_language IS NOT NULL AND primary_language &lt;&gt; ''
            <if test="blockedKeys != null and blockedKeys.size() > 0">
                AND repo_key NOT IN
                <foreach collection="blockedKeys" item="k" open="(" separator="," close=")">#{k}</foreach>
            </if>
            <if test="blockedNames != null and blockedNames.size() > 0">
                AND LOWER(full_name) NOT IN
                <foreach collection="blockedNames" item="n" open="(" separator="," close=")">#{n}</foreach>
            </if>
        </where>
        GROUP BY primary_language
        ORDER BY count DESC, name ASC
        LIMIT 60
        </script>
        """)
    @Options(timeout = 3)
    List<TrendCatalogFacetCount> findCatalogLanguageCountsExcluding(@Param("blockedKeys") List<String> blockedKeys,
                                                                    @Param("blockedNames") List<String> blockedNames);

    /** 排除已屏蔽仓库后聚合技术赛道分布。 */
    @Select("""
        <script>
        SELECT latest_category AS name, COUNT(*) AS count
        FROM tool_trend_repo_catalog
        <where>
            latest_category IS NOT NULL AND latest_category &lt;&gt; ''
            <if test="blockedKeys != null and blockedKeys.size() > 0">
                AND repo_key NOT IN
                <foreach collection="blockedKeys" item="k" open="(" separator="," close=")">#{k}</foreach>
            </if>
            <if test="blockedNames != null and blockedNames.size() > 0">
                AND LOWER(full_name) NOT IN
                <foreach collection="blockedNames" item="n" open="(" separator="," close=")">#{n}</foreach>
            </if>
        </where>
        GROUP BY latest_category
        ORDER BY count DESC, name ASC
        </script>
        """)
    @Options(timeout = 3)
    List<TrendCatalogFacetCount> findCatalogCategoryCountsExcluding(@Param("blockedKeys") List<String> blockedKeys,
                                                                    @Param("blockedNames") List<String> blockedNames);

    /** 排除已屏蔽仓库后统计资料库检索命中总数。 */
    @Select("""
        <script>
        SELECT COUNT(*)
        FROM tool_trend_repo_catalog
        <where>
            <if test="qPattern != null">
                AND (
                    full_name LIKE #{qPattern} ESCAPE '\\\\'
                    OR latest_definition LIKE #{qPattern} ESCAPE '\\\\'
                    OR description LIKE #{qPattern} ESCAPE '\\\\'
                )
            </if>
            <if test="cat != null">AND latest_category = #{cat}</if>
            <if test="lang != null">AND primary_language = #{lang}</if>
            <if test="risingOnly">AND is_rising_star = 1</if>
            <if test="blockedKeys != null and blockedKeys.size() > 0">
                AND repo_key NOT IN
                <foreach collection="blockedKeys" item="k" open="(" separator="," close=")">#{k}</foreach>
            </if>
            <if test="blockedNames != null and blockedNames.size() > 0">
                AND LOWER(full_name) NOT IN
                <foreach collection="blockedNames" item="n" open="(" separator="," close=")">#{n}</foreach>
            </if>
        </where>
        </script>
        """)
    @Options(timeout = 3)
    long countCatalogSearchExcluding(@Param("qPattern") String qPattern,
                                     @Param("cat") String cat,
                                     @Param("lang") String lang,
                                     @Param("risingOnly") boolean risingOnly,
                                     @Param("blockedKeys") List<String> blockedKeys,
                                     @Param("blockedNames") List<String> blockedNames);

    /** 排除已屏蔽仓库后分页检索资料库（排序列严格走白名单静态分支）。 */
    @Select("""
        <script>
        SELECT repo_key, repository_id, full_name, repo_url,
               first_period_date, latest_period_date, effective_days,
               best_rank, latest_rank, latest_total_stars, peak_stars_added, latest_stars_added,
               primary_language, latest_category, has_insight, is_rising_star,
               latest_definition, description, updated_at
        FROM tool_trend_repo_catalog
        <where>
            <if test="qPattern != null">
                AND (
                    full_name LIKE #{qPattern} ESCAPE '\\\\'
                    OR latest_definition LIKE #{qPattern} ESCAPE '\\\\'
                    OR description LIKE #{qPattern} ESCAPE '\\\\'
                )
            </if>
            <if test="cat != null">AND latest_category = #{cat}</if>
            <if test="lang != null">AND primary_language = #{lang}</if>
            <if test="risingOnly">AND is_rising_star = 1</if>
            <if test="blockedKeys != null and blockedKeys.size() > 0">
                AND repo_key NOT IN
                <foreach collection="blockedKeys" item="k" open="(" separator="," close=")">#{k}</foreach>
            </if>
            <if test="blockedNames != null and blockedNames.size() > 0">
                AND LOWER(full_name) NOT IN
                <foreach collection="blockedNames" item="n" open="(" separator="," close=")">#{n}</foreach>
            </if>
        </where>
        <choose>
            <when test="sort == 'days'">
                ORDER BY effective_days DESC, latest_period_date DESC, best_rank ASC
            </when>
            <when test="sort == 'peak_stars'">
                ORDER BY (peak_stars_added IS NULL) ASC, peak_stars_added DESC, latest_period_date DESC, best_rank ASC
            </when>
            <when test="sort == 'total_stars'">
                ORDER BY (latest_total_stars IS NULL) ASC, latest_total_stars DESC, latest_period_date DESC, best_rank ASC
            </when>
            <otherwise>
                ORDER BY latest_period_date DESC, best_rank ASC, effective_days DESC
            </otherwise>
        </choose>
        LIMIT #{limit} OFFSET #{offset}
        </script>
        """)
    @Options(timeout = 3)
    List<TrendRepoCatalogRecord> searchCatalogExcluding(@Param("qPattern") String qPattern,
                                                        @Param("cat") String cat,
                                                        @Param("lang") String lang,
                                                        @Param("risingOnly") boolean risingOnly,
                                                        @Param("sort") String sort,
                                                        @Param("limit") int limit,
                                                        @Param("offset") int offset,
                                                        @Param("blockedKeys") List<String> blockedKeys,
                                                        @Param("blockedNames") List<String> blockedNames);
}
