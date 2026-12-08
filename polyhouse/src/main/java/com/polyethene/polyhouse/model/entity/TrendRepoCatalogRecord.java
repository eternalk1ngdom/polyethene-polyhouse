package com.polyethene.polyhouse.model.entity;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 星潮去重开源项目派生目录行实体（对应 005 迁移表 tool_trend_repo_catalog）。
 * 仅供服务端派生索引写入与后续只读查询服务使用，严禁直接作为 Controller 出入参。
 * @param repoKey 规范去重主键（id:<githubId> 或小写 name:<owner/repo>）
 * @param repositoryId GitHub 数字稳定编号，缺失为 null
 * @param fullName 最近有效现身时的仓库全名 owner/repo
 * @param repoUrl 已校验的 GitHub HTTPS 链接
 * @param firstPeriodDate 首次有效上榜日期
 * @param latestPeriodDate 最近有效上榜日期
 * @param effectiveDays 累计有效更新天数（仅计 UPDATED 日）
 * @param bestRank 历史最高名次（1 最高）
 * @param latestRank 最近一次有效上榜名次
 * @param latestTotalStars 最近有效上榜时的总星标数
 * @param peakStarsAdded 历史有效上榜期间单日峰值新增星标
 * @param latestStarsAdded 最近有效上榜时的单日新增星标
 * @param primaryLanguage 主要编程语言
 * @param latestCategory 最近有效解读所属 8 大赛道代号
 * @param hasInsight 是否至少拥有过一次可用中文 AI 解读
 * @param isRisingStar 按最新有效快照判定的早期潜力仓标记
 * @param latestDefinition 最近中文一句定位摘要（已截断 ≤ 300 字符）
 * @param description GitHub 原始简介截断副本（≤ 500 字符）
 * @param updatedAt 派生索引同步时间（UTC）
 */
public record TrendRepoCatalogRecord(
        String repoKey,
        String repositoryId,
        String fullName,
        String repoUrl,
        LocalDate firstPeriodDate,
        LocalDate latestPeriodDate,
        int effectiveDays,
        int bestRank,
        int latestRank,
        Long latestTotalStars,
        Long peakStarsAdded,
        Long latestStarsAdded,
        String primaryLanguage,
        String latestCategory,
        boolean hasInsight,
        boolean isRisingStar,
        String latestDefinition,
        String description,
        LocalDateTime updatedAt
) { }
